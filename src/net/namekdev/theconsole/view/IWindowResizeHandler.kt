package net.namekdev.theconsole.view

internal interface IWindowResizeHandler {
	fun beginResize(fallbackPointerY: Int): Boolean
	fun updateResize(fallbackPointerY: Int)
	fun endResize(fallbackPointerY: Int)
	fun cancelResize()
	fun resetHeight()
}
