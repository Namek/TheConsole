package net.namekdev.theconsole.utils

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.*

class SingleInstanceLockTest {
	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	@Test
	def void acquiresLockDeliversIpcMessageAndReleasesCleanly() {
		val lockDir = tempFolder.newFolder("lock-test").toPath
		val latch = new CountDownLatch(1)
		val received = new AtomicReference<String>()

		val first = SingleInstanceLock.tryAcquire(lockDir, [msg |
			received.set(msg)
			latch.countDown()
		])
		assertNotNull("First instance should acquire lock", first)

		try {
			val second = SingleInstanceLock.tryAcquire(lockDir, null)
			assertNull("Second instance should not acquire lock while first holds it", second)

			assertTrue("IPC message should send successfully", SingleInstanceLock.sendMessage(lockDir, "open"))
			assertTrue("First instance should receive IPC message", latch.await(5, TimeUnit.SECONDS))
			assertEquals("open", received.get)
		}
		finally {
			first.close()
		}

		// After closing first instance, a new instance can acquire the lock
		val reacquired = SingleInstanceLock.tryAcquire(lockDir, null)
		assertNotNull("Lock should be acquirable after close", reacquired)
		reacquired.close()
	}
}
