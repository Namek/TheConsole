const query = args && args.length > 0 ? args.join(' ').trim() : '';
const url = query
	? `https://www.youtube.com/results?search_query=${encodeURIComponent(query)}`
	: 'https://www.youtube.com';

console.log(`Opening ${url}`);
Utils.openUrl(url);
console.hide();
