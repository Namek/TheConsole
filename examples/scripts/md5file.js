/// provides: argumentCompletion

const ALGORITHMS = {
	md5: 'MD5',
	sha1: 'SHA-1',
	sha256: 'SHA-256',
	sha512: 'SHA-512'
};

if (argToComplete) {
	if (argToComplete === '-noargs') {
		return Object.keys(ALGORITHMS);
	}
	const pathMatches = Java.from(Utils.completePath(argToComplete));
	if (pathMatches.length > 0) {
		return pathMatches;
	}
	const prefix = argToComplete.toLowerCase();
	const algoMatches = Object.keys(ALGORITHMS).filter(a => a.startsWith(prefix));
	return algoMatches.length > 0 ? algoMatches : null;
}

assertInfo(
	args && (args.length === 1 || args.length === 2),
	[
		'Usages:',
		' - md5file <filepath>',
		' - md5file <md5|sha1|sha256|sha512> <filepath>'
	].join('\n')
);

let algorithm = 'MD5';
let filepath = args[0];

if (args.length === 2) {
	const key = args[0].toLowerCase();
	assert(Object.prototype.hasOwnProperty.call(ALGORITHMS, key), `Unsupported algorithm: ${args[0]} (use md5, sha1, sha256, or sha512)`);
	algorithm = ALGORITHMS[key];
	filepath = args[1];
}

const File = Java.type('java.io.File');
const FileInputStream = Java.type('java.io.FileInputStream');
const DigestInputStream = Java.type('java.security.DigestInputStream');
const MessageDigest = Java.type('java.security.MessageDigest');
const HexFormat = Java.type('java.util.HexFormat');
const ByteArray = Java.type('byte[]');

const file = new File(filepath);
assert(file.isFile(), `Not a file: ${filepath}`);

const md = MessageDigest.getInstance(algorithm);
const buffer = new ByteArray(8192);
const dis = new DigestInputStream(new FileInputStream(file), md);

try {
	while (dis.read(buffer) !== -1) { }
}
finally {
	dis.close();
}

console.log(HexFormat.of().formatHex(md.digest()));
