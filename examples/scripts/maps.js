const query = args && args.length > 0 ? args.join(' ').trim() : '';
const url = query
	? `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(query)}`
	: 'https://www.google.com/maps';

console.log(`Opening ${url}`);
Utils.openUrl(url);
console.hide();
