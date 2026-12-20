const BufferedReader = Java.type('java.io.BufferedReader');
const File = Java.type('java.io.File');
const InputStreamReader = Java.type('java.io.InputStreamReader');
const JavaString = Java.type('java.lang.String');
const ProcessBuilder = Java.type('java.lang.ProcessBuilder');
const StandardCharsets = Java.type('java.nio.charset.StandardCharsets');

const SENTINEL = '__THECONSOLE_BASH_DONE_7f9a3c__';
const MAX_COMPLETION_PREVIEW = 40;

const scope = {
	storage: null,
	process: null,
	reader: null,
	writer: null
};

function isWindows() {
	return System.getProperty('os.name', '').toLowerCase().includes('win');
}

function findBashExecutable() {
	const configured = scope.storage && scope.storage.has('bashPath')
		? scope.storage.get('bashPath')
		: null;
	if (configured && new File(configured).isFile()) {
		return configured;
	}

	const candidates = isWindows()
		? [
			'C:\\Program Files\\Git\\bin\\bash.exe',
			'C:\\Program Files (x86)\\Git\\bin\\bash.exe',
			'C:\\msys64\\usr\\bin\\bash.exe',
			'C:\\cygwin64\\bin\\bash.exe',
			'C:\\cygwin\\bin\\bash.exe',
			'C:\\Windows\\System32\\bash.exe'
		]
		: [
			'/opt/homebrew/bin/bash',
			'/usr/local/bin/bash',
			'/bin/bash',
			'/usr/bin/bash'
		];

	for (const candidate of candidates) {
		if (new File(candidate).isFile()) {
			return candidate;
		}
	}

	return isWindows() ? 'bash.exe' : 'bash';
}

function escapeSingleQuoted(value) {
	return value.replace(/'/g, "'\\''");
}

function findCommonPrefix(items) {
	let prefix = items[0];
	for (let i = 1; i < items.length; i++) {
		while (!items[i].startsWith(prefix) && prefix.length > 0) {
			prefix = prefix.slice(0, -1);
		}
	}
	return prefix;
}

function cleanupProcess() {
	const proc = scope.process;
	scope.process = null;
	scope.reader = null;
	scope.writer = null;

	if (proc) {
		try {
			proc.getOutputStream().close();
		}
		catch (e) { }
		try {
			if (proc.isAlive()) {
				proc.destroy();
				if (proc.isAlive()) {
					proc.destroyForcibly();
				}
			}
		}
		catch (e) { }
	}
}

function runInBash(commandText) {
	if (!scope.process || !scope.process.isAlive()) {
		return { exited: true, lines: [] };
	}

	const payload = `${commandText}\nprintf '%s\\n' '${SENTINEL}'\n`;
	scope.writer.write(new JavaString(payload).getBytes(StandardCharsets.UTF_8));
	scope.writer.flush();

	const lines = [];
	while (true) {
		const line = scope.reader.readLine();
		if (line === null) {
			return { exited: true, lines };
		}
		if (line === SENTINEL) {
			return { exited: false, lines };
		}
		if (line.endsWith(SENTINEL)) {
			const beforeSentinel = line.slice(0, line.length - SENTINEL.length);
			if (beforeSentinel.length > 0) {
				lines.push(beforeSentinel);
			}
			return { exited: false, lines };
		}
		lines.push(line);
	}
}

module.exports = {
	onload: function() {
		scope.storage = this.Storage;
	},

	onunload: function() {
		cleanupProcess();
	},

	commandLineHandler: {
		init: function() {
			cleanupProcess();

			const bashExe = findBashExecutable();
			try {
				const pb = new ProcessBuilder(bashExe, '--noprofile', '--norc');
				pb.redirectErrorStream(true);
				pb.directory(new File(System.getProperty('user.home', '.')));

				scope.process = pb.start();
				scope.reader = new BufferedReader(
					new InputStreamReader(scope.process.getInputStream(), StandardCharsets.UTF_8)
				);
				scope.writer = scope.process.getOutputStream();

				this.context.output.addTextEntry(`Bash REPL active (${bashExe}). Type "exit" or press Ctrl+E to leave.`);
			}
			catch (err) {
				cleanupProcess();
				this.context.output.addErrorEntry(`Failed to start bash (${bashExe}): ${err}`);
				this.context.commandLineService.resetHandler();
			}
		},

		handleCompletion: function(input) {
			if (!scope.process || !scope.process.isAlive()) {
				return;
			}

			const lastSpace = input.lastIndexOf(' ');
			const isFirstToken = lastSpace < 0;
			const token = isFirstToken ? input : input.slice(lastSpace + 1);
			const prefixPart = isFirstToken ? '' : input.slice(0, lastSpace + 1);

			const compgenFlag = isFirstToken ? '-c' : '-f';
			const cmd = `compgen ${compgenFlag} -- '${escapeSingleQuoted(token)}' | sort -u`;

			try {
				const result = runInBash(cmd);
				if (result.exited) {
					cleanupProcess();
					this.context.commandLineService.resetHandler();
					return;
				}

				const matches = result.lines.filter(line => line.length > 0);
				if (matches.length === 0) {
					return;
				}

				const replacement = matches.length === 1 ? matches[0] : findCommonPrefix(matches);
				this.utils.setInput(prefixPart + replacement);

				if (matches.length > 1) {
					const preview = matches.length > MAX_COMPLETION_PREVIEW
						? `${matches.slice(0, MAX_COMPLETION_PREVIEW).join('\n')}\n... (${matches.length - MAX_COMPLETION_PREVIEW} more)`
						: matches.join('\n');
					this.utils.setInputEntry(preview);
				}
				else {
					this.utils.setInputEntry(null);
				}
			}
			catch (err) {
				this.context.output.addErrorEntry(`Completion error: ${err}`);
			}
		},

		handleExecution: function(input, utils, context) {
			context.output.addInputEntry(input);
			const trimmed = input.trim();
			if (!trimmed) {
				return;
			}
			if (trimmed === 'clear') {
				context.output.clear();
				return;
			}

			try {
				const result = runInBash(input);
				if (result.lines.length > 0) {
					context.output.addTextEntry(result.lines.join('\n'));
				}
				if (result.exited || !scope.process || !scope.process.isAlive()) {
					cleanupProcess();
					context.output.addTextEntry('Bash session ended.');
					context.commandLineService.resetHandler();
				}
			}
			catch (err) {
				cleanupProcess();
				context.output.addErrorEntry(`Bash error: ${err}`);
				context.commandLineService.resetHandler();
			}
		},

		dispose: function() {
			const wasAlive = scope.process !== null;
			cleanupProcess();
			if (wasAlive && this.context) {
				this.context.output.addTextEntry('Exited Bash REPL.');
			}
		}
	}
};
