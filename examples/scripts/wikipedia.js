/// provides: argumentCompletion

const LANGUAGES = ['en', 'pl', 'de', 'es', 'fr', 'it', 'ja', 'ko', 'nl', 'pt', 'ru', 'sv', 'uk', 'zh'];

if (argToComplete) {
	if (argToComplete === '-noargs') {
		return LANGUAGES;
	}
	const prefix = argToComplete.toLowerCase();
	const matches = LANGUAGES.filter(lang => lang.startsWith(prefix));
	return matches.length > 0 ? matches : null;
}

assertInfo(
	args && args.length > 0,
	[
		'Usages:',
		' - wikipedia quantum mechanics',
		' - wikipedia pl Warszawa',
		' - wikipedia en GraalVM'
	].join('\n')
);

let lang = 'en';
let words = args;

if (LANGUAGES.includes(args[0].toLowerCase())) {
	lang = args[0].toLowerCase();
	words = args.slice(1);
}

const query = words.join(' ').trim();
const url = query
	? `https://${lang}.wikipedia.org/w/index.php?search=${encodeURIComponent(query)}`
	: `https://${lang}.wikipedia.org`;

console.log(`Opening ${url}`);
Utils.openUrl(url);
console.hide();
