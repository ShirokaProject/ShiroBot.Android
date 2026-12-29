//! Native aarch64-linux-musl launcher for CoreCLR (ShiroBot) on Android.
//!
//! Responsibilities:
//! 1. Intercept SIGSYS for `get_mempolicy` (blocked by Android seccomp) and return `-ENOSYS`
//!    so CoreCLR falls back cleanly instead of terminating.
//! 2. Export `gethostname` and `uname` so .NET `Environment.MachineName` reports the Android
//!    device name passed via `SHIROBOT_DEVICE_NAME` instead of kernel `localhost`.
//! 3. Dynamically load `libhostfxr.so` and invoke `hostfxr_main_startupinfo`.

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

comptime {
    assert(@sizeOf([16]u64) == 128);
    assert(@offsetOf(Aarch64Ucontext, "mcontext") == 176);
    assert(@offsetOf(Aarch64Ucontext, "mcontext") + @offsetOf(Aarch64Mcontext, "regs") == 184);
}

const enosys_neg: u64 = @bitCast(@as(i64, -@as(i64, @intFromEnum(linux.E.NOSYS))));
const get_mempolicy_nr: i32 = @intCast(@intFromEnum(linux.SYS.get_mempolicy));

pub export fn main(argc: c_int, argv: [*][*:0]u8) callconv(.c) c_int {
    installSigsysHandler();
    if (argc != 4) return 2;

    const hostfxr_path = argv[1];
    const dotnet_root = argv[2];
    const app_dll_path = argv[3];

    const handle = std.c.dlopen(hostfxr_path, .{ .NOW = true }) orelse {
        writeStderrError(std.c.dlerror());
        return 3;
    };

    const symbol = std.c.dlsym(handle, "hostfxr_main_startupinfo") orelse return 4;
    const entry: HostFxrEntry = @ptrCast(@alignCast(symbol));
    const host_args = [_][*:0]const u8{ argv[0], "--no-console" };
    return entry(2, &host_args, argv[0], dotnet_root, app_dll_path);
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
