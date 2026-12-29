package org.shiroka.bot

import android.net.LocalServerSocket
import android.net.LocalSocket
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

internal class AndroidDns : Closeable {
    val name: String = "shirobot-${UUID.randomUUID()}"
    private val listener = LocalServerSocket(name)
    private val pool = Executors.newFixedThreadPool(4)
    @Volatile
    private var closed = false

    init {
        Thread(::serve, "AndroidDNS").start()
    }

    private fun serve() {
        while (!closed) {
            try {
                val client = listener.accept()
                if (closed || client.peerCredentials.uid != android.os.Process.myUid()) {
                    client.close()
                    continue
                }
                try {
                    pool.execute { resolve(client) }
                } catch (_: RejectedExecutionException) {
                    client.close()
                }
            } catch (_: IOException) {
                if (!closed) Bot.log("系统 DNS 服务中断")
                break
            }
        }
    }

    private fun resolve(client: LocalSocket) {
        try {
            client.use { socket ->
                socket.soTimeout = 8000
                val input = DataInputStream(socket.inputStream)
                val query = ByteArray(input.readUnsignedByte())
                input.readFully(query)
                val host = String(query, StandardCharsets.UTF_8)
                if (host.isEmpty() || host.indexOf('\u0000') >= 0) return
                val out = socket.outputStream
                try {
                    val answers = InetAddress.getAllByName(host)
                    for (address in answers) {
                        val bytes = address.address
                        out.write(bytes.size)
                        out.write(bytes)
                    }
                } catch (_: UnknownHostException) {
                    Bot.log("DNS 解析失败 · $host")
                }
                out.write(0)
            }
        } catch (_: IOException) {
            // client cancelled
        }
    }

    override fun close() {
        closed = true
        try {
            listener.close()
        } catch (_: IOException) {
        }
        pool.shutdownNow()
    }
}
