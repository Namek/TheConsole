package net.namekdev.theconsole.view.api

import net.namekdev.theconsole.view.screen.ScreenInfo

interface IWindowController {
	var isVisible: Boolean

	fun setPosition(x: Int, y: Int)
	val x: Int
	val y: Int

	fun setSize(width: Int, height: Int)
	val width: Int
	val height: Int

	var opacity: Float

	fun toggleVisible()

	val screenCount: Int
	val currentScreenIndex: Int
	val currentScreen: ScreenInfo?
	val screens: List<ScreenInfo>

	fun setScreen(index: Int): Boolean
	fun setScreen(screenId: String): Boolean
	fun moveToNextScreen(): Boolean
	fun moveToPreviousScreen(): Boolean
	fun moveToCursorScreen()
	fun moveToPrimaryScreen()

	var screenMode: String
	var cursorVisibleBehavior: String
	var chosenScreenFallback: String
	fun pinCurrentScreen(): Boolean
	fun pinScreen(index: Int): Boolean

	fun getHeightRatioForCurrentScreen(): Double
	fun setHeightRatioForCurrentScreen(ratio: Double)
	fun resetHeightForCurrentScreen()
}
