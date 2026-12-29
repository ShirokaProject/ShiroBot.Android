//! Native aarch64-linux-musl launcher for CoreCLR (ShiroBot) on Android.
//!
//! Responsibilities:
//! 1. Intercept SIGSYS for `get_mempolicy` (blocked by Android seccomp) and return `-ENOSYS`
//!    so CoreCLR falls back cleanly instead of terminating.
//! 2. Export `gethostname` and `uname` so .NET `Environment.MachineName` reports the Android
//!    device name passed via `SHIROBOT_DEVICE_NAME` instead of kernel `localhost`.
//! 3. Dynamically load `libhostfxr.so` and run either a .NET single-file bundle via
//!    `hostfxr_main_bundle_startupinfo` or a regular managed DLL via `hostfxr_main_startupinfo`.

const std = @import("std");
const linux = std.os.linux;
const assert = std.debug.assert;

const HostFxrEntry = *const fn (
    argc: c_int,
    argv: [*]const [*:0]const u8,
    host_path: [*:0]const u8,
    dotnet_root: [*:0]const u8,
    app_path: [*:0]const u8,
) callconv(.c) c_int;

const HostFxrBundleEntry = *const fn (
    argc: c_int,
    argv: [*]const [*:0]const u8,
    host_path: [*:0]const u8,
    dotnet_root: [*:0]const u8,
    app_path: [*:0]const u8,
    bundle_header_offset: i64,
) callconv(.c) c_int;

const SigAltStack = extern struct {
    sp: ?*anyopaque,
    flags: c_int,
    size: usize,
};

const Aarch64Mcontext = extern struct {
    fault_address: u64,
    regs: [31]u64,
    sp: u64,
    pc: u64,
    pstate: u64,
    reserved: [256]u128 align(16),
};

const Aarch64Ucontext = extern struct {
    flags: u64,
    link: ?*Aarch64Ucontext,
    stack: SigAltStack,
    sigmask: [16]u64,
    mcontext: Aarch64Mcontext,
};

// Official .NET single-file apphost bundle marker (preceded by little-endian i64 header offset).
const bundle_signature = [32]u8{
    0x8b, 0x12, 0x02, 0xb9, 0x6a, 0x61, 0x20, 0x38,
    0x72, 0x7b, 0x93, 0x02, 0x14, 0xd7, 0xa0, 0x32,
    0x13, 0xf5, 0xb9, 0xe6, 0xef, 0xae, 0x33, 0x18,
    0xee, 0x3b, 0x2d, 0xce, 0x24, 0xb3, 0x6a, 0xae,
};

const apphost_scan_bytes_max: usize = 512 * 1024;
const scan_chunk_bytes: usize = 16 * 1024;
const scan_overlap_bytes: usize = 8 + bundle_signature.len;
const host_args_max: usize = 32;

comptime {
    assert(@sizeOf([16]u64) == 128);
    assert(@offsetOf(Aarch64Ucontext, "mcontext") == 176);
    assert(@offsetOf(Aarch64Ucontext, "mcontext") + @offsetOf(Aarch64Mcontext, "regs") == 184);
    assert(bundle_signature.len == 32);
    assert(scan_overlap_bytes == 40);
    assert(scan_chunk_bytes > scan_overlap_bytes);
}

const enosys_neg: u64 = @bitCast(@as(i64, -@as(i64, @intFromEnum(linux.E.NOSYS))));
const get_mempolicy_nr: i32 = @intCast(@intFromEnum(linux.SYS.get_mempolicy));

pub export fn main(argc: c_int, argv: [*][*:0]u8) callconv(.c) c_int {
    installSigsysHandler();
    if (argc < 4) return 2;

    const hostfxr_path = argv[1];
    const dotnet_root = argv[2];
    const app_path = argv[3];

    const handle = std.c.dlopen(hostfxr_path, .{ .NOW = true }) orelse {
        writeStderrError(std.c.dlerror());
        return 3;
    };

    var host_args: [host_args_max][*:0]const u8 = undefined;
    const bundle_offset = detectBundleHeaderOffset(app_path);
    const effective_host_path: [*:0]const u8 = if (bundle_offset != null) app_path else argv[0];
    host_args[0] = effective_host_path;

    var host_argc: usize = 1;
    if (argc == 4) {
        host_args[1] = "--no-console";
        host_argc = 2;
    } else {
        const extra_count: usize = @min(@as(usize, @intCast(argc - 4)), host_args_max - 1);
        for (0..extra_count) |index| {
            host_args[1 + index] = argv[4 + index];
        }
        host_argc = 1 + extra_count;
    }
    assert(host_argc >= 1);
    assert(host_argc <= host_args_max);

    if (bundle_offset) |header_offset| {
        const symbol = std.c.dlsym(handle, "hostfxr_main_bundle_startupinfo") orelse return 5;
        const entry: HostFxrBundleEntry = @ptrCast(@alignCast(symbol));
        // hostfxr expects host_path = bundle ELF on disk, app_path = "<host_path>.dll" inside bundle.
        var virtual_app_buf: [4096]u8 = undefined;
        const bundle_app_path = appendDllSuffix(&virtual_app_buf, app_path) orelse return 6;
        return entry(
            @intCast(host_argc),
            &host_args,
            effective_host_path,
            dotnet_root,
            bundle_app_path,
            header_offset,
        );
    }

    const symbol = std.c.dlsym(handle, "hostfxr_main_startupinfo") orelse return 4;
    const entry: HostFxrEntry = @ptrCast(@alignCast(symbol));
    return entry(@intCast(host_argc), &host_args, effective_host_path, dotnet_root, app_path);
}

pub export fn gethostname(name_opt: ?[*]u8, len: usize) callconv(.c) c_int {
    const name = name_opt orelse return 0;
    if (len == 0) return 0;

    if (deviceNameOverride()) |device_name| {
        copyCString(name, len, device_name);
        return 0;
    }

    var uts: linux.utsname = undefined;
    if (linux.errno(linux.uname(&uts)) != .SUCCESS) return -1;
    const nodename = std.mem.sliceTo(&uts.nodename, 0);
    copyCString(name, len, nodename);
    return 0;
}

pub export fn uname(uts_opt: ?*linux.utsname) callconv(.c) c_int {
    const uts = uts_opt orelse return -1;
    if (linux.errno(linux.uname(uts)) != .SUCCESS) return -1;

    if (deviceNameOverride()) |device_name| {
        copyCString(&uts.nodename, uts.nodename.len, device_name);
    }
    return 0;
}

fn appendDllSuffix(buf: []u8, path: [*:0]const u8) ?[*:0]const u8 {
    const src = std.mem.span(path);
    const suffix = ".dll";
    if (src.len + suffix.len + 1 > buf.len) return null;
    @memcpy(buf[0..src.len], src);
    @memcpy(buf[src.len .. src.len + suffix.len], suffix);
    buf[src.len + suffix.len] = 0;
    return @ptrCast(buf.ptr);
}

fn detectBundleHeaderOffset(app_path: [*:0]const u8) ?i64 {
    const open_rc = linux.open(app_path, .{ .ACCMODE = .RDONLY, .CLOEXEC = true }, 0);
    if (linux.errno(open_rc) != .SUCCESS) return null;
    const fd: linux.fd_t = @intCast(open_rc);
    defer _ = linux.close(fd);

    var buffer: [scan_overlap_bytes + scan_chunk_bytes]u8 = undefined;
    var carried: usize = 0;
    var scanned: usize = 0;
    const max_iterations = (apphost_scan_bytes_max / scan_chunk_bytes) + 2;

    for (0..max_iterations) |_| {
        if (scanned >= apphost_scan_bytes_max) break;
        const read_rc = linux.read(fd, buffer[carried .. carried + scan_chunk_bytes].ptr, scan_chunk_bytes);
        if (linux.errno(read_rc) != .SUCCESS) return null;
        if (read_rc == 0) break;

        const valid_len = carried + read_rc;
        scanned += read_rc;

        if (valid_len >= scan_overlap_bytes) {
            if (std.mem.indexOf(u8, buffer[8..valid_len], &bundle_signature)) |rel_pos| {
                const offset_bytes = buffer[rel_pos..][0..8];
                const header_offset = std.mem.readInt(i64, offset_bytes, .little);
                if (header_offset > 0) return header_offset;
                return null;
            }
            const keep = scan_overlap_bytes - 1;
            std.mem.copyForwards(u8, buffer[0..keep], buffer[valid_len - keep .. valid_len]);
            carried = keep;
        } else {
            carried = valid_len;
        }
    }
    return null;
}

fn installSigsysHandler() void {
    const action: linux.Sigaction = .{
        .handler = .{ .sigaction = sigsysHandler },
        .mask = linux.sigemptyset(),
        .flags = linux.SA.SIGINFO,
    };
    const rc = linux.sigaction(.SYS, &action, null);
    assert(linux.errno(rc) == .SUCCESS);
}

fn sigsysHandler(
    sig: linux.SIG,
    info: *const linux.siginfo_t,
    ctx_opt: ?*anyopaque,
) callconv(.c) void {
    _ = sig;
    const syscall_nr = info.fields.sigsys.syscall;
    if (syscall_nr == get_mempolicy_nr) {
        if (ctx_opt) |ctx_ptr| {
            const uctx: *Aarch64Ucontext = @ptrCast(@alignCast(ctx_ptr));
            uctx.mcontext.regs[0] = enosys_neg;
            return;
        }
    }

    var msg_buf: [64]u8 = undefined;
    const msg = std.fmt.bufPrint(&msg_buf, "Unsupported syscall {d}\n", .{syscall_nr}) catch
        "Unsupported syscall\n";
    _ = linux.write(2, msg.ptr, msg.len);
    linux.exit_group(159);
}

fn deviceNameOverride() ?[]const u8 {
    const raw = std.c.getenv("SHIROBOT_DEVICE_NAME") orelse return null;
    const slice = std.mem.span(raw);
    if (slice.len == 0) return null;
    return slice;
}

fn copyCString(dest: [*]u8, dest_len: usize, src: []const u8) void {
    assert(dest_len > 0);
    const copy_len = @min(src.len, dest_len - 1);
    @memcpy(dest[0..copy_len], src[0..copy_len]);
    dest[copy_len] = 0;
}

fn writeStderrError(err_opt: ?[*:0]const u8) void {
    const err_ptr = err_opt orelse return;
    const err_slice = std.mem.span(err_ptr);
    if (err_slice.len > 0) {
        _ = linux.write(2, err_slice.ptr, err_slice.len);
    }
    const newline = "\n";
    _ = linux.write(2, newline.ptr, newline.len);
}
