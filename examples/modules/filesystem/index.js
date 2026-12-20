const File = Java.type('java.io.File');
const Files = Java.type('java.nio.file.Files');
const Paths = Java.type('java.nio.file.Paths');
const StandardCharsets = Java.type('java.nio.charset.StandardCharsets');

const scope = {
	storage: null
};

function getHomeDir() {
	return System.getProperty('user.home', '.');
}

function getCurrentPath() {
	const saved = scope.storage ? scope.storage.get('path') : null;
	if (saved && new File(saved).isDirectory()) {
		return saved;
	}
	const fallback = Paths.get(getHomeDir()).toAbsolutePath().normalize().toString();
	if (scope.storage) {
		scope.storage.set('path', fallback);
	}
	return fallback;
}

function setCurrentPath(path) {
	if (scope.storage) {
		scope.storage.set('path', path);
		scope.storage.save();
	}
}

function expandHome(rawPath) {
	if (rawPath === '~') {
		return getHomeDir();
	}
	if (rawPath.startsWith('~/') || rawPath.startsWith('~\\')) {
		return getHomeDir() + File.separator + rawPath.slice(2);
	}
	return rawPath;
}

function resolvePath(rawPath) {
	if (!rawPath) {
		return new File(getCurrentPath());
	}
	const expanded = expandHome(rawPath);
	const direct = new File(expanded);
	if (direct.isAbsolute()) {
		return direct;
	}
	return new File(getCurrentPath(), expanded);
}

function normalizeSlashes(path) {
	return String(path).replace(/\\/g, '/').replace(/\/+/g, '/');
}

function completeRelativeOrAbsolutePath(arg) {
	const currentDir = normalizeSlashes(getCurrentPath()).replace(/\/+$/, '');

	if (arg === '-noargs') {
		const entries = new File(currentDir).listFiles();
		if (!entries) {
			return null;
		}
		const names = Java.from(entries)
			.map(f => f.isDirectory() ? `${f.getName()}/` : f.getName())
			.sort((a, b) => a.toLowerCase().localeCompare(b.toLowerCase()));
		return names.length > 0 ? names : null;
	}

	const expanded = expandHome(arg);
	const isRelative = !new File(expanded).isAbsolute();
	const queryPath = isRelative ? `${currentDir}/${expanded}` : expanded;
	const rawMatches = Java.from(Utils.completePath(queryPath));

	if (rawMatches.length === 0) {
		return null;
	}

	if (!isRelative) {
		return rawMatches;
	}

	const prefix = `${currentDir}/`;
	const lowerPrefix = prefix.toLowerCase();
	return rawMatches.map(match => {
		const normalized = normalizeSlashes(match);
		return normalized.toLowerCase().startsWith(lowerPrefix)
			? normalized.slice(prefix.length)
			: normalized;
	});
}

function pwd(args) {
	assert(!args || args.length === 0, 'Usage: pwd (takes no arguments)');
	console.log(getCurrentPath());
}
pwd._completeArgument = () => null;

function cd(args) {
	assert(!args || args.length <= 1, 'Usage: cd [path]');

	const target = (!args || args.length === 0)
		? new File(getHomeDir())
		: resolvePath(args[0]);

	assert(target.isDirectory(), `Not a directory: ${args && args.length > 0 ? args[0] : target.getPath()}`);

	const normalizedPath = Paths.get(target.getCanonicalPath()).normalize().toString();
	setCurrentPath(normalizedPath);
	console.log(normalizedPath);
}

function ls(args) {
	assert(!args || args.length <= 1, 'Usage: ls [path]');

	const target = (args && args.length === 1)
		? resolvePath(args[0])
		: new File(getCurrentPath());

	assert(target.exists(), `Path does not exist: ${args && args.length === 1 ? args[0] : target.getPath()}`);

	if (target.isFile()) {
		console.log(target.getName());
		return;
	}

	const entries = target.listFiles();
	assert(entries !== null, `Cannot read directory: ${target.getPath()}`);

	const sorted = Java.from(entries).sort((a, b) => {
		if (a.isDirectory() !== b.isDirectory()) {
			return a.isDirectory() ? -1 : 1;
		}
		return a.getName().toLowerCase().localeCompare(b.getName().toLowerCase());
	});

	if (sorted.length === 0) {
		console.log('(empty)');
		return;
	}

	const lines = sorted.map(f => f.isDirectory() ? `${f.getName()}/` : f.getName());
	console.log(lines.join('\n'));
}

function cat(args) {
	assertInfo(args && args.length === 1, 'Usage: cat <filepath>');

	const target = resolvePath(args[0]);
	assert(target.isFile(), `Not a file: ${target.getPath()}`);

	console.log(Files.readString(target.toPath(), StandardCharsets.UTF_8));
}

module.exports = {
	onload: function() {
		scope.storage = this.Storage.getGlobalStorage('filesystem');
		getCurrentPath();
	},
	onunload: function() {
		if (scope.storage) {
			scope.storage.save();
		}
	},
	completeArgument: completeRelativeOrAbsolutePath,
	commands: {
		pwd,
		cd,
		ls,
		cat
	}
};
