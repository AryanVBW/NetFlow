package com.netflow.predict.engine

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [TunDevice] backed by the descriptor returned from VpnService.Builder.establish().
 *
 * The platform opens the TUN device with `O_NONBLOCK`, so a plain read returns immediately when
 * no packet is queued. [read] therefore waits in `poll(2)` on the device and on a private wake
 * pipe: it blocks without spinning, and [close] writes to the pipe to release a waiting reader
 * at once (closing a descriptor does not wake a thread blocked in poll).
 */
class ParcelFileDescriptorTun(private val pfd: ParcelFileDescriptor) : TunDevice {
    private val fd: FileDescriptor = pfd.fileDescriptor
    private val input = FileInputStream(fd)
    private val output = FileOutputStream(fd)
    private val wakePipe: Array<FileDescriptor> = Os.pipe()

    private val tunPoll = StructPollfd().apply {
        fd = this@ParcelFileDescriptorTun.fd
        events = OsConstants.POLLIN.toShort()
    }
    private val wakePoll = StructPollfd().apply {
        fd = wakePipe[0]
        events = OsConstants.POLLIN.toShort()
    }
    private val pollSet = arrayOf(tunPoll, wakePoll)

    /** Held while polling so [close] never releases descriptors a reader is still polling. */
    private val pollLock = Any()

    private val closing = AtomicBoolean(false)

    @Volatile
    private var closed = false

    override fun read(buffer: ByteArray): Int {
        while (!closed) {
            synchronized(pollLock) {
                if (closed) return -1
                tunPoll.revents = 0
                wakePoll.revents = 0
                try {
                    Os.poll(pollSet, -1)
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EINTR) return -1
                }
            }
            if (closed) return -1
            val revents = tunPoll.revents.toInt()
            if (revents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL) != 0) return -1
            if (revents and OsConstants.POLLIN == 0) continue
            val n = try {
                input.read(buffer)
            } catch (_: IOException) {
                return -1
            }
            // 0 means EAGAIN on the non-blocking descriptor (another reader won the race).
            if (n != 0) return n
        }
        return -1
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (!closed) output.write(buffer, offset, length)
    }

    override fun close() {
        if (!closing.compareAndSet(false, true)) return
        closed = true
        try {
            Os.write(wakePipe[1], WAKE_BYTE, 0, 1)
        } catch (_: Exception) {
        }
        synchronized(pollLock) {
            try { input.close() } catch (_: Exception) {}
            try { output.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
            try { Os.close(wakePipe[0]) } catch (_: Exception) {}
            try { Os.close(wakePipe[1]) } catch (_: Exception) {}
        }
    }

    private companion object {
        val WAKE_BYTE = byteArrayOf(1)
    }
}
