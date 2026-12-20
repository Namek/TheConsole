const USAGE = [
	'Usages:',
	' - random              random integer in [0, 2147483647]',
	' - random <max>        random integer in [0, max - 1]',
	' - random <min> <max>  random integer in [min, max]'
].join('\n');

assertInfo(!args || args.length <= 2, USAGE);

function parseIntStrict(value) {
	if (typeof value !== 'string' || !/^-?\d+$/.test(value)) {
		return NaN;
	}
	const num = Number(value);
	return Number.isSafeInteger(num) ? num : NaN;
}

if (!args || args.length === 0) {
	console.log(Math.floor(Math.random() * 2147483648));
	return;
}

if (args.length === 1) {
	const max = parseIntStrict(args[0]);
	assert(Number.isSafeInteger(max) && max > 0, 'Expected a positive integer for <max>.');
	console.log(Math.floor(Math.random() * max));
	return;
}

const min = parseIntStrict(args[0]);
const max = parseIntStrict(args[1]);
assert(Number.isSafeInteger(min) && Number.isSafeInteger(max), 'Expected integer values for <min> and <max>.');
assert(min <= max, 'Left value must be less than or equal to right value.');

console.log(min + Math.floor(Math.random() * (max - min + 1)));
