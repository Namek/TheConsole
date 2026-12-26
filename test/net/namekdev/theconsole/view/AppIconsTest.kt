package net.namekdev.theconsole.view

import java.awt.image.MultiResolutionImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconsTest {
	@Test
	fun swingWindowIconsLoadAllExpectedSizesWithTransparency() {
		val icons = AppIcons.swingWindowIcons()
		assertEquals(listOf(16, 24, 32, 48, 64, 128, 256), icons.map { it.width })
		for (img in icons) {
			assertEquals(img.width, img.height)
			val cornerAlpha = (img.getRGB(0, 0) ushr 24) and 0xFF
			val centerAlpha = (img.getRGB(img.width / 2, img.height / 2) ushr 24) and 0xFF
			assertEquals("Corner should be transparent for ${img.width}px icon", 0, cornerAlpha)
			assertTrue("Center should be opaque for ${img.width}px icon", centerAlpha > 200)
		}
	}

	@Test
	fun trayIconReturnsMultiResolutionImageForHiDpi() {
		val trayImage = AppIcons.trayIconImage()
		assertNotNull(trayImage)
		assertTrue(trayImage is MultiResolutionImage)
		val variants = (trayImage as MultiResolutionImage).resolutionVariants
		assertEquals(listOf(16, 24, 32, 48, 64), variants.map { it.getWidth(null) })
	}

	@Test
	fun taskbarIconProvidesPlatformSpecificVariants() {
		val winIcon = AppIcons.taskbarIconImage(isMac = false)
		val macIcon = AppIcons.taskbarIconImage(isMac = true)
		assertNotNull(winIcon)
		assertNotNull(macIcon)
		assertEquals(256, winIcon!!.width)
		assertEquals(256, macIcon!!.width)
	}
}
