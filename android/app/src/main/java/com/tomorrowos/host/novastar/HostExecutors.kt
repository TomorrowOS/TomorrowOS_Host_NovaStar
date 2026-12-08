package com.tomorrowos.host.novastar

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** The threads the host works on. Disk and network work never runs on the main thread. */
class HostExecutors {
    val main: Handler = Handler(Looper.getMainLooper())

    val io: ExecutorService = Executors.newFixedThreadPool(6, object : ThreadFactory {
        private val counter = AtomicInteger(1)
        override fun newThread(runnable: Runnable): Thread {
            return Thread(runnable, "tomorrowos-io-" + counter.getAndIncrement()).also { it.isDaemon = true }
        }
    })

    fun shutdown() {
        io.shutdownNow()
    }
}
