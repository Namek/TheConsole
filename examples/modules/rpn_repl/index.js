const CONSTANTS = {
	pi: Math.PI,
	e: Math.E
};

const UNARY_OPS = {
	sqrt: a => {
		if (a < 0) throw new Error('Cannot take square root of a negative number.');
		return Math.sqrt(a);
	},
	abs: a => Math.abs(a),
	neg: a => -a,
	sin: a => Math.sin(a),
	cos: a => Math.cos(a),
	ln: a => {
		if (a <= 0) throw new Error('Logarithm requires a positive number.');
		return Math.log(a);
	},
	log: a => {
		if (a <= 0) throw new Error('Logarithm requires a positive number.');
		return Math.log10(a);
	}
};

const BINARY_OPS = {
	'+': (a, b) => a + b,
	'-': (a, b) => a - b,
	'*': (a, b) => a * b,
	'/': (a, b) => {
		if (b === 0) throw new Error('Division by zero.');
		return a / b;
	},
	'%': (a, b) => {
		if (b === 0) throw new Error('Modulo by zero.');
		return a % b;
	},
	'^': (a, b) => Math.pow(a, b)
};

const STACK_OPS = ['dup', 'swap', 'drop', 'sum'];
const ALL_WORDS = [
	...Object.keys(CONSTANTS),
	...Object.keys(UNARY_OPS),
	...STACK_OPS,
	'help', 'clear', 'exit'
].sort();

const HELP_TEXT = [
	'RPN Calculator REPL (press Ctrl+E or type "exit" to leave)',
	'Example: 3 4 + 2 *   =>  14',
	'Binary:  +  -  *  /  %  ^',
	'Unary:   sqrt  abs  neg  sin  cos  ln  log',
	'Const:   pi  e',
	'Stack:   dup  swap  drop  sum'
].join('\n');

function evaluateRpn(input) {
	const tokens = input.trim().split(/\s+/);
	const stack = [];

	for (const rawToken of tokens) {
		const token = rawToken.toLowerCase();

		if (/^[+-]?(\d+(\.\d*)?|\.\d+)$/.test(rawToken)) {
			stack.push(Number(rawToken));
			continue;
		}

		if (Object.prototype.hasOwnProperty.call(CONSTANTS, token)) {
			stack.push(CONSTANTS[token]);
			continue;
		}

		if (Object.prototype.hasOwnProperty.call(BINARY_OPS, token)) {
			if (stack.length < 2) {
				throw new Error(`Not enough operands for "${rawToken}".`);
			}
			const b = stack.pop();
			const a = stack.pop();
			stack.push(BINARY_OPS[token](a, b));
			continue;
		}

		if (Object.prototype.hasOwnProperty.call(UNARY_OPS, token)) {
			if (stack.length < 1) {
				throw new Error(`Not enough operands for "${rawToken}".`);
			}
			stack.push(UNARY_OPS[token](stack.pop()));
			continue;
		}

		if (token === 'dup') {
			if (stack.length < 1) throw new Error('Stack is empty for "dup".');
			stack.push(stack[stack.length - 1]);
			continue;
		}
		if (token === 'swap') {
			if (stack.length < 2) throw new Error('Need 2 values for "swap".');
			const b = stack.pop();
			const a = stack.pop();
			stack.push(b, a);
			continue;
		}
		if (token === 'drop') {
			if (stack.length < 1) throw new Error('Stack is empty for "drop".');
			stack.pop();
			continue;
		}
		if (token === 'sum') {
			const total = stack.reduce((acc, n) => acc + n, 0);
			stack.length = 0;
			stack.push(total);
			continue;
		}

		throw new Error(`Unknown token: "${rawToken}".`);
	}

	if (stack.length === 0) {
		throw new Error('Empty result stack.');
	}
	if (stack.length > 1) {
		throw new Error(`Too many values left on stack: [${stack.join(', ')}]`);
	}
	return stack[0];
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

module.exports = {
	commandLineHandler: {
		init: function() {
			this.context.output.addTextEntry(HELP_TEXT);
		},

		handleCompletion: function(input) {
			const match = input.match(/([A-Za-z]+)$/);
			if (!match) {
				return;
			}
			const prefix = match[1].toLowerCase();
			const matches = ALL_WORDS.filter(w => w.startsWith(prefix));
			if (matches.length === 0) {
				return;
			}
			const replacement = matches.length === 1 ? matches[0] : findCommonPrefix(matches);
			this.utils.setInput(input.slice(0, input.length - match[1].length) + replacement);
			if (matches.length > 1) {
				this.utils.setInputEntry(matches.join('\n'));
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

			const lower = trimmed.toLowerCase();
			if (lower === 'help') {
				context.output.addTextEntry(HELP_TEXT);
				return;
			}
			if (lower === 'clear') {
				context.output.clear();
				return;
			}
			if (lower === 'exit') {
				context.commandLineService.resetHandler();
				return;
			}

			try {
				const result = evaluateRpn(trimmed);
				context.output.addTextEntry(String(result));
			}
			catch (err) {
				context.output.addErrorEntry(err.message || String(err));
			}
		},

		dispose: function() {
			this.context.output.addTextEntry('Exited RPN REPL.');
		}
	}
};
