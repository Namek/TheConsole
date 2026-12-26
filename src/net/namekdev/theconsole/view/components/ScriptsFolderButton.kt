package net.namekdev.theconsole.view.components

class ScriptsFolderButton : HeaderIconButton(FOLDER_DOWNLOAD_SVG, "open scripts") {
	companion object {
		// Material Design "folder-download" icon path (24x24 viewBox)
		private const val FOLDER_DOWNLOAD_SVG =
			"M20,6H12L10,4H4C2.89,4 2,4.89 2,6V18A2,2 0 0,0 4,20H20A2,2 0 0,0 22,18V8C22,6.89 21.1,6 20,6M19,14L15,18L11,14H14V10H16V14H19Z"
	}
}
