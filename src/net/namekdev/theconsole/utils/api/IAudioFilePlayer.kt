package net.namekdev.theconsole.utils.api

interface IAudioFilePlayer {
	fun playSync(filePath: String): Boolean
	fun play(filePath: String): Boolean
}
