//! Android DNS bridge linked into musl libc (`lookup_name.c`).
//!
//! Forwards DNS lookups over an abstract Unix domain socket (`SHIROBOT_DNS`) to the
//! Android Kotlin host (`AndroidDns.kt`), avoiding `/etc/resolv.conf` which does not
//! exist on Android.

const std = @import("std");
const linux = std.os.linux;
const assert = std.debug.assert;

/// Exact ABI layout of musl's internal `struct address` in `src/network/lookup.h`.
pub const Address = extern struct {
    family: c_int,
    scopeid: c_uint,
    addr: [16]u8,
    sortkey: c_int,
};

const SockAddrUn = extern struct {
    family: u16,
    path: [108]u8,
};

const max_addrs: usize = 48;
const max_host_len: usize = 255;
const max_responses: usize = 256;
const eai_noname: c_int = -2;
const eai_again: c_int = -3;

comptime {
    assert(@sizeOf(Address) == 28);
    assert(@offsetOf(SockAddrUn, "path") == 2);
}

extern fn getenv(name: [*:0]const u8) callconv(.c) ?[*:0]u8;

pub export fn android_lookup(
    buf: [*]Address,
    name_cstr: [*:0]const u8,
    family: c_int,
) callconv(.c) c_int {
    const socket_name_raw = getenv("SHIROBOT_DNS") orelse return eai_again;
    const socket_name = std.mem.span(socket_name_raw);
    if (socket_name.len == 0 or socket_name.len >= 107) return eai_again;

    const host = std.mem.span(name_cstr);
    if (host.len == 0 or host.len > max_host_len) return eai_again;

    const sock_rc = linux.socket(linux.AF.UNIX, linux.SOCK.STREAM | linux.SOCK.CLOEXEC, 0);
    if (linux.errno(sock_rc) != .SUCCESS) return eai_again;
    const fd: i32 = @intCast(sock_rc);
    defer _ = linux.close(fd);

    const timeout: linux.timeval = .{ .sec = 8, .usec = 0 };
    const timeout_bytes: [*]const u8 = @ptrCast(&timeout);
    _ = linux.setsockopt(fd, linux.SOL.SOCKET, linux.SO.RCVTIMEO, timeout_bytes, @sizeOf(linux.timeval));
    _ = linux.setsockopt(fd, linux.SOL.SOCKET, linux.SO.SNDTIMEO, timeout_bytes, @sizeOf(linux.timeval));

    var addr: SockAddrUn = .{
        .family = linux.AF.UNIX,
        .path = @splat(0),
    };
    // Abstract namespace Unix socket: leading NUL byte followed by socket name.
    @memcpy(addr.path[1 .. 1 + socket_name.len], socket_name);
    const addr_len: linux.socklen_t = @intCast(@offsetOf(SockAddrUn, "path") + 1 + socket_name.len);
    if (linux.errno(linux.connect(fd, @ptrCast(&addr), addr_len)) != .SUCCESS) {
        return eai_again;
    }

    var query: [max_host_len + 1]u8 = undefined;
    query[0] = @intCast(host.len);
    @memcpy(query[1 .. 1 + host.len], host);
    const query_len = host.len + 1;
    const send_rc = linux.sendto(fd, &query, query_len, linux.MSG.NOSIGNAL, null, 0);
    if (linux.errno(send_rc) != .SUCCESS or send_rc != query_len) {
        return eai_again;
    }

    var count: usize = 0;
    var rc: c_int = eai_again;
    var steps: usize = 0;
    while (count < max_addrs and steps < max_responses) : (steps += 1) {
        var size_byte: [1]u8 = undefined;
        const n_size = linux.recvfrom(fd, &size_byte, 1, 0, null, null);
        if (linux.errno(n_size) != .SUCCESS or n_size != 1) break;

        const ip_len = size_byte[0];
        if (ip_len == 0) {
            rc = eai_noname;
            break;
        }
        if (ip_len != 4 and ip_len != 16) break;

        var ip_bytes: [16]u8 = @splat(0);
        const n_ip = linux.recvfrom(fd, &ip_bytes, ip_len, linux.MSG.WAITALL, null, null);
        if (linux.errno(n_ip) != .SUCCESS or n_ip != ip_len) break;

        const af: c_int = if (ip_len == 4) linux.AF.INET else linux.AF.INET6;
        if (family != linux.AF.UNSPEC and family != af) continue;

        buf[count] = .{
            .family = af,
            .scopeid = 0,
            .addr = ip_bytes,
            .sortkey = 0,
        };
        count += 1;
    }

    return if (count > 0) @intCast(count) else rc;
}
