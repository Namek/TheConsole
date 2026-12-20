assertInfo(
	args && args.length > 0,
	[
		'Usages:',
		' - www github.com',
		' - www https://namekdev.net'
	].join('\n')
);

let rawUrl = args.join(' ').trim();
if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(rawUrl)) {
	rawUrl = `https://${rawUrl}`;
}

const url = encodeURI(rawUrl);
console.log(`Opening ${url}`);
Utils.openUrl(url);
console.hide();
