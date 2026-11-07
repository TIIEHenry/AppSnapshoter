package tiiehenry.android.snapshot.provider.filesystem

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.FileDescriptor
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Read end of a FIFO plus a write end this process holds itself. A FIFO
 * with no writer reads as EOF, so without the placeholder a read that runs
 * before tar opens its end would end the stream early.
 */
internal class HeldFifo(val input: InputStream, private val placeholder: Closeable) {
    /** Drops the placeholder; the reader sees EOF once tar's end is closed too. */
    fun release() {
        runCatching { placeholder.close() }
    }

    fun close() {
        release()
        runCatching { input.close() }
    }
}

/** Opens the read end first: a non-blocking write open with no reader fails with ENXIO. */
internal fun openHeldFifo(path: String): HeldFifo {
    val input = openFifoReader(path)
    val placeholder = try {
        openFifoPlaceholder(path)
    } catch (error: Exception) {
        runCatching { input.close() }
        throw error
    }
    return HeldFifo(input, placeholder)
}

/**
 * Opens the read end without waiting for a writer, then restores blocking
 * reads. The stream owns the descriptor: Android's `FileInputStream(fd)`
 * neither closes it nor wakes a blocked read, which cancel relies on.
 */
private fun openFifoReader(path: String): InputStream {
    val descriptor = Os.open(
        path,
        OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,
        0
    )
    try {
        val flags = Os.fcntlInt(descriptor, OsConstants.F_GETFL, 0)
        Os.fcntlInt(descriptor, OsConstants.F_SETFL, flags and OsConstants.O_NONBLOCK.inv())
        return ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor))
    } finally {
        runCatching { Os.close(descriptor) }
    }
}

private fun openFifoPlaceholder(path: String): Closeable {
    val descriptor = Os.open(
        path,
        OsConstants.O_WRONLY or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,
        0
    )
    return DescriptorCloser(descriptor)
}

private class DescriptorCloser(private val descriptor: FileDescriptor) : Closeable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) Os.close(descriptor)
    }
}
