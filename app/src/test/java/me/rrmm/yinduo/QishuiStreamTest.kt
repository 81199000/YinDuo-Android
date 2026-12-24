package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.qishui.QishuiStreams
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

/**
 * 汽水「边下边解边放」：服务端还在慢慢发，播放端已经能读、能放；
 * 读到还没写到的地方要等着，下完改名成正式缓存，取消要删半成品。
 */
class QishuiStreamTest {

    /** 一个最小 HTTP 服务：先发 pauseAt 字节，歇 pauseMs，再把剩下的分批发。 */
    private fun serve(file: ByteArray, pauseAt: Int, pauseMs: Long): Pair<ServerSocket, String> {
        val ss = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!ss.isClosed) {
                val sock = try { ss.accept() } catch (e: Exception) { break }
                Thread {
                    try {
                        sock.use { s ->
                            val input = s.getInputStream()
                            val sb = StringBuilder()
                            while (!sb.endsWith("\r\n\r\n")) {
                                val c = input.read()
                                if (c < 0) return@use
                                sb.append(c.toChar())
                            }
                            val out = s.getOutputStream()
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/mp4\r\nContent-Length: " +
                                "${file.size}\r\nConnection: close\r\n\r\n").toByteArray())
                            out.write(file, 0, pauseAt)
                            out.flush()
                            Thread.sleep(pauseMs)
                            val rest = file.size - pauseAt
                            val chunk = maxOf(1, rest / 4)
                            var at = pauseAt
                            while (at < file.size) {
                                val n = minOf(chunk, file.size - at)
                                out.write(file, at, n)
                                out.flush()
                                at += n
                                Thread.sleep(40)
                            }
                        }
                    } catch (e: Exception) {
                        // 客户端取消 / 断开：正常
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        return ss to "http://127.0.0.1:${ss.localPort}/a.m4a"
    }

    private fun readAll(stream: me.rrmm.yinduo.qishui.QishuiStream, total: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var at = 0
        while (at < total) {
            val n = stream.readAt(at, buf, 0, minOf(buf.size, total - at))
            if (n < 0) break
            out.write(buf, 0, n)
            at += n
        }
        return out.toByteArray()
    }

    @Test fun playsWhileServerStillSending() {
        val b = QishuiFixtures.build(sampleCount = 8, sampleSize = 256, subsample = false)
        val pauseAt = b.headLen + 256
        val (server, url) = serve(b.file, pauseAt, 900)
        val dir = Files.createTempDirectory("qs-stream").toFile()
        val token = "t-live"
        val finalFile = File(dir, "out.m4a")
        try {
            val s = QishuiStreams.start(token, "qishui:1", url, 0, 60000, b.key, dir, finalFile)
            runBlocking { s.awaitReady() }
            assertEquals(b.file.size, s.totalBytes())
            val early = s.writtenBytes()
            assertTrue("能放时还没下完：$early/${b.file.size}", early < b.file.size)
            assertTrue("能放时连头都没写完", early >= pauseAt)

            val got = readAll(s, b.file.size)
            assertArrayEquals(b.plain, got)

            // 下完会改名成正式缓存，不留半成品
            val deadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < deadline && !(finalFile.isFile && finalFile.length() == b.file.size.toLong())) {
                Thread.sleep(30)
            }
            assertTrue("下完没改名成 $finalFile", finalFile.isFile)
            assertEquals(b.file.size.toLong(), finalFile.length())
            assertArrayEquals(b.plain, finalFile.readBytes())
            assertFalse(File(dir, ".$token.stream").exists())
            // 下完后再读末尾：读到最后一个字节，再往下就是 -1
            assertEquals(1, s.readAt(b.file.size - 1, ByteArray(4), 0, 1))
            assertEquals(-1, s.readAt(b.file.size, ByteArray(4), 0, 1))
        } finally {
            QishuiStreams.clear()
            runCatching { server.close() }
            dir.deleteRecursively()
        }
    }

    @Test fun cancelStopsAndDeletesPartial() {
        val b = QishuiFixtures.build(sampleCount = 8, sampleSize = 256, subsample = false)
        val pauseAt = b.headLen + 256
        val (server, url) = serve(b.file, pauseAt, 4000)
        val dir = Files.createTempDirectory("qs-stream").toFile()
        val token = "t-cancel"
        val finalFile = File(dir, "out.m4a")
        try {
            val s = QishuiStreams.start(token, "qishui:2", url, 0, 60000, b.key, dir, finalFile)
            runBlocking { s.awaitReady() }
            assertEquals(pauseAt, s.writtenBytes())
            QishuiStreams.discard(token, s)
            val err = runCatching { s.readAt(pauseAt, ByteArray(16), 0, 16) }.exceptionOrNull()
            assertTrue("取消后读应该抛 IOException，实际 $err", err is IOException)
            assertFalse("半成品没删", File(dir, ".$token.stream").exists())
            assertFalse("不该生成完成文件", finalFile.exists())
        } finally {
            QishuiStreams.clear()
            runCatching { server.close() }
            dir.deleteRecursively()
        }
    }

    @Test fun keepDropsSongsOutsideWindow() {
        val b = QishuiFixtures.build(sampleCount = 8, sampleSize = 256, subsample = false)
        val (server, url) = serve(b.file, b.headLen + 256, 3000)
        val dir = Files.createTempDirectory("qs-stream").toFile()
        try {
            val a = QishuiStreams.start("t-keep-a", "qishui:11", url, 0, 60000, b.key, dir, File(dir, "a.m4a"))
            val c = QishuiStreams.start("t-keep-b", "qishui:22", url, 0, 60000, b.key, dir, File(dir, "b.m4a"))
            QishuiStreams.keep(setOf("qishui:11"))
            assertTrue("窗口里的该留着", !a.dead)
            assertTrue("窗口外的该停掉", c.dead)
            assertFalse("窗口外的半成品该删", File(dir, ".t-keep-b.stream").exists())
        } finally {
            QishuiStreams.clear()
            runCatching { server.close() }
            dir.deleteRecursively()
        }
    }
}
