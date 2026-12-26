package net.namekdev.theconsole.view

import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.Taskbar
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javafx.scene.image.Image as FxImage
import net.namekdev.theconsole.utils.PathUtils

object AppIcons {
	private const val RESOURCE_PREFIX = "/net/namekdev/theconsole/view/icons/"
	private val STANDARD_SIZES = listOf(16, 24, 32, 48, 64, 128, 256)
	private val TRAY_SIZES = listOf(16, 24, 32, 48, 64)

	private val awtBySize: Map<Int, BufferedImage> by lazy {
		buildMap {
			for (size in STANDARD_SIZES) {
				loadBufferedImage("icon-$size.png")?.let { put(size, it) }
			}
		}
	}

	private val macTaskbarImage: BufferedImage? by lazy {
		loadBufferedImage("icon-macos-256.png") ?: awtBySize[256]
	}

	fun swingWindowIcons(): List<BufferedImage> =
		STANDARD_SIZES.mapNotNull { awtBySize[it] }

	fun fxWindowIcons(): List<FxImage> =
		STANDARD_SIZES.mapNotNull { size -> loadFxImage("icon-$size.png") }

	fun trayIconImage(): Image? {
		val variants: List<Image> = TRAY_SIZES.mapNotNull { awtBySize[it] }
		return when {
			variants.isEmpty() -> null
			variants.size == 1 -> variants.first()
			else -> BaseMultiResolutionImage(*variants.toTypedArray())
		}
	}

	fun taskbarIconImage(isMac: Boolean = PathUtils.IS_MAC): BufferedImage? =
		if (isMac) macTaskbarImage else (awtBySize[256] ?: awtBySize.values.lastOrNull())

	fun applyTaskbarIcon() {
		if (GraphicsEnvironment.isHeadless()) return
		try {
			if (!Taskbar.isTaskbarSupported()) return
			val taskbar = Taskbar.getTaskbar()
			if (!taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) return
			taskbarIconImage()?.let { taskbar.iconImage = it }
		} catch (_: UnsupportedOperationException) {
		} catch (_: SecurityException) {
		} catch (_: Exception) {
		}
	}

	private fun loadBufferedImage(fileName: String): BufferedImage? {
		val stream = AppIcons::class.java.getResourceAsStream("$RESOURCE_PREFIX$fileName") ?: return null
		return stream.use { ImageIO.read(it) }
	}

	private fun loadFxImage(fileName: String): FxImage? {
		val stream = AppIcons::class.java.getResourceAsStream("$RESOURCE_PREFIX$fileName") ?: return null
		return stream.use { input ->
			val image = FxImage(input)
			if (image.isError) null else image
		}
	}
}
