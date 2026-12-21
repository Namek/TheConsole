package net.namekdev.theconsole.utils

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SingleInstanceLockTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun acquiresLockDeliversIpcMessageAndReleasesCleanly() {
		val lockDir = tempFolder.newFolder("lock-test").toPath()
		val latch = CountDownLatch(1)
		val received = AtomicReference<String>()

		val first = SingleInstanceLock.tryAcquire(lockDir) { msg ->
			received.set(msg)
			latch.countDown()
		}
		assertNotNull("First instance should acquire lock", first)

		first!!.use {
			val second = SingleInstanceLock.tryAcquire(lockDir, null)
			assertNull("Second instance should not acquire lock while first holds it", second)

			assertTrue("IPC message should send successfully", SingleInstanceLock.sendMessage(lockDir, "open"))
			assertTrue("First instance should receive IPC message", latch.await(5, TimeUnit.SECONDS))
			assertEquals("open", received.get())
		}

		// After closing first instance, a new instance can acquire the lock
		val reacquired = SingleInstanceLock.tryAcquire(lockDir, null)
		assertNotNull("Lock should be acquirable after close", reacquired)
		reacquired!!.close()
	}
}
