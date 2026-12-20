function findCommonPrefix(items) {
	if (items.length === 0) {
		return '';
	}
	let prefix = items[0];
	for (let i = 1; i < items.length; i++) {
		while (!items[i].startsWith(prefix) && prefix.length > 0) {
			prefix = prefix.slice(0, -1);
		}
	}
	return prefix;
}

function collectPropertyNames(target) {
	const seen = new Set();
	let current = target;
	while (current !== null && current !== undefined) {
		for (const name of Object.getOwnPropertyNames(current)) {
			seen.add(name);
		}
		current = Object.getPrototypeOf(current);
	}
	return Array.from(seen).sort();
}

function formatResult(value) {
	if (value === undefined) {
		return 'undefined';
	}
	if (value === null) {
		return 'null';
	}
	if (typeof value === 'object') {
		try {
			return JSON.stringify(value, null, 2);
		}
		catch (e) {
			return String(value);
		}
	}
	return String(value);
}

module.exports = {
	commandLineHandler: {
		init: function() {
			this.context.output.addTextEntry('JavaScript REPL active (press Ctrl+E to exit).');
		},

		handleCompletion: function(input) {
			const match = input.match(/([A-Za-z_$][\w$.]*)$/);
			if (!match) {
				return;
			}

			const expr = match[1];
			const startIdx = input.length - expr.length;
			const lastDot = expr.lastIndexOf('.');

			let target = globalThis;
			let prefix = expr;
			let baseExpr = '';

			if (lastDot >= 0) {
				const chain = expr.slice(0, lastDot).split('.');
				prefix = expr.slice(lastDot + 1);
				baseExpr = `${expr.slice(0, lastDot)}.`;

				for (const part of chain) {
					if (target === null || target === undefined) {
						return;
					}
					target = target[part];
				}
			}

			if (target === null || target === undefined) {
				return;
			}

			const matches = collectPropertyNames(target).filter(name => name.startsWith(prefix));
			if (matches.length === 0) {
				return;
			}

			const replacement = matches.length === 1 ? matches[0] : findCommonPrefix(matches);
			this.utils.setInput(input.slice(0, startIdx) + baseExpr + replacement);

			if (matches.length > 1) {
				const preview = matches.length > 30
					? `${matches.slice(0, 30).join('\n')}\n... (${matches.length - 30} more)`
					: matches.join('\n');
				this.utils.setInputEntry(preview);
			}
			else {
				this.utils.setInputEntry(null);
			}
		},

		handleExecution: function(input, utils, context) {
			context.output.addInputEntry(input);
			const trimmed = input.trim();
			if (!trimmed) {
				return;
			}
			if (trimmed === 'exit') {
				context.commandLineService.resetHandler();
				return;
			}

			try {
				const result = (0, eval)(input);
				context.output.addTextEntry(formatResult(result));
			}
			catch (err) {
				context.output.addErrorEntry(String(err));
			}
		},

		dispose: function() {
			this.context.output.addTextEntry('Exited JavaScript REPL.');
		}
	}
};
