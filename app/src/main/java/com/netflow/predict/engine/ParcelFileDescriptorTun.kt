package com.netflow.predict.engine

import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream

/** [TunDevice] backed by the descriptor returned from VpnService.Builder.establish(). */
class ParcelFileDescriptorTun(private val pfd: ParcelFileDescriptor) : TunDevice {
    private val input = FileInputStream(pfd.fileDescriptor)
    private val output = FileOutputStream(pfd.fileDescriptor)

    @Volatile
    private var closed = false

    override fun read(buffer: ByteArray): Int {
        if (closed) return -1
        return try {
            input.read(buffer)
        } catch (_: Exception) {
            -1
        }
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (!closed) output.write(buffer, offset, length)
    }

    override fun close() {
        if (closed) return
        closed = true
        try { input.close() } catch (_: Exception) {}
        try { output.close() } catch (_: Exception) {}
        try { pfd.close() } catch (_: Exception) {}
    }
}
