/// provides: argumentCompletion

const USAGE = [
	'Usages:',
	' - currency 12 gbp eur',
	' - currency gbp eur',
	' - currency 100 usd eur pln ars',
	' - currency refresh'
].join('\n');

const PRIMARY_URL = 'https://open.er-api.com/v6/latest/USD';
const FALLBACK_URL = 'https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@latest/v1/currencies/usd.json';
const CACHE_KEY = 'ratesCache';
const MAX_CACHE_SECONDS = 3600;

const DEFAULT_CURRENCIES = [
	'USD', 'EUR', 'PLN', 'ARS', 'GBP', 'CHF', 'JPY', 'CAD', 'AUD',
	'CZK', 'SEK', 'NOK', 'DKK', 'HUF', 'UAH', 'BRL', 'MXN', 'CNY',
	'INR', 'KRW', 'TRY', 'NZD', 'SGD', 'HKD', 'ZAR', 'BTC', 'ETH'
];

function readCache() {
	if (typeof Storage === 'undefined' || !Storage || !Storage.has(CACHE_KEY)) {
		return null;
	}
	try {
		const raw = Storage.get(CACHE_KEY);
		if (!raw) {
			return null;
		}
		const parsed = JSON.parse(raw);
		if (parsed && parsed.rates && typeof parsed.rates === 'object') {
			return parsed;
		}
	}
	catch (e) { }
	return null;
}

function saveCache(cache) {
	if (typeof Storage === 'undefined' || !Storage) {
		return;
	}
	try {
		Storage.set(CACHE_KEY, JSON.stringify(cache));
		Storage.save();
	}
	catch (e) { }
}

if (argToComplete) {
	if (argToComplete === '-noargs') {
		return ['ARS', 'EUR', 'GBP', 'PLN', 'USD'];
	}
	if (!/^[a-zA-Z]+$/.test(argToComplete)) {
		return null;
	}

	const prefix = argToComplete.toUpperCase();
	const cachedForCompletion = readCache();
	const codes = (cachedForCompletion ? Object.keys(cachedForCompletion.rates) : DEFAULT_CURRENCIES.slice()).sort();
	const matches = codes.filter(code => code.startsWith(prefix));

	return matches.length > 0 ? matches : null;
}

function parseNumber(str) {
	if (typeof str !== 'string') {
		return NaN;
	}
	const normalized = str.replace(/,/g, '.');
	if (!/^-?(\d+(\.\d*)?|\.\d+)$/.test(normalized)) {
		return NaN;
	}
	return parseFloat(normalized);
}

function normalizeRates(rawRates) {
	const rates = {};
	for (const key of Object.keys(rawRates)) {
		const code = key.toUpperCase();
		const value = rawRates[key];
		if (typeof value === 'number' && Number.isFinite(value) && value > 0) {
			rates[code] = value;
		}
	}
	rates.USD = 1;
	return rates;
}

function fetchPrimary() {
	const raw = Utils.requestUrl(PRIMARY_URL);
	if (!raw) {
		return null;
	}
	try {
		const data = JSON.parse(raw);
		if (data && data.result === 'success' && data.rates) {
			const nowSec = Math.floor(Date.now() / 1000);
			const nextUpdate = data.time_next_update_unix || (nowSec + MAX_CACHE_SECONDS);
			let expiresAt = Math.min(nowSec + MAX_CACHE_SECONDS, nextUpdate);
			if (expiresAt <= nowSec) {
				expiresAt = nowSec + 300;
			}
			return {
				source: 'open.er-api.com',
				updated: data.time_last_update_utc || '',
				fetchedAt: nowSec,
				expiresAt,
				rates: normalizeRates(data.rates)
			};
		}
	}
	catch (e) { }
	return null;
}

function fetchFallback() {
	const raw = Utils.requestUrl(FALLBACK_URL);
	if (!raw) {
		return null;
	}
	try {
		const data = JSON.parse(raw);
		if (data && data.usd && typeof data.usd === 'object') {
			const nowSec = Math.floor(Date.now() / 1000);
			return {
				source: 'currency-api',
				updated: data.date || '',
				fetchedAt: nowSec,
				expiresAt: nowSec + MAX_CACHE_SECONDS,
				rates: normalizeRates(data.usd)
			};
		}
	}
	catch (e) { }
	return null;
}

function getRates(forceRefresh) {
	const nowSec = Math.floor(Date.now() / 1000);
	const cached = readCache();

	if (!forceRefresh && cached && cached.expiresAt && cached.expiresAt > nowSec &&
		(!cached.fetchedAt || cached.fetchedAt <= nowSec + 60)) {
		return cached;
	}

	const fresh = fetchPrimary() || fetchFallback();
	if (fresh) {
		saveCache(fresh);
		return fresh;
	}

	if (cached) {
		cached.stale = true;
		return cached;
	}

	return null;
}

function hasAllCodes(rates, fromCode, targetCodes) {
	return typeof rates[fromCode] === 'number' &&
		targetCodes.every(code => typeof rates[code] === 'number');
}

function trimTrailingZeros(fixedStr, minDecimals) {
	const dot = fixedStr.indexOf('.');
	if (dot < 0) {
		return fixedStr;
	}
	let end = fixedStr.length;
	while (end > dot + 1 + minDecimals && fixedStr.charAt(end - 1) === '0') {
		end--;
	}
	if (end === dot + 1) {
		end = dot;
	}
	return fixedStr.substring(0, end);
}

function formatValue(value, isUnitRate) {
	if (value === 0) {
		return '0';
	}
	const abs = Math.abs(value);
	if (abs >= 100) {
		return value.toFixed(2);
	}
	if (abs >= 1) {
		return isUnitRate ? trimTrailingZeros(value.toFixed(4), 2) : value.toFixed(2);
	}
	if (abs >= 0.01) {
		return trimTrailingZeros(value.toFixed(4), 2);
	}
	const decimals = Math.min(12, Math.max(6, Math.ceil(-Math.log10(abs)) + 2));
	return trimTrailingZeros(value.toFixed(decimals), 0);
}

assertInfo(args && args.length > 0, USAGE);

if (args.length === 1 && args[0].toLowerCase() === 'refresh') {
	const refreshed = getRates(true);
	assert(refreshed !== null && !refreshed.stale, 'Failed to fetch exchange rates.');
	const count = Object.keys(refreshed.rates).length;
	const updatedPart = refreshed.updated ? `, updated ${refreshed.updated}` : '';
	console.log(`Exchange rates refreshed (${count} currencies from ${refreshed.source}${updatedPart}).`);
	return;
}

const parsedAmount = parseNumber(args[0]);
const hasAmount = !Number.isNaN(parsedAmount);
const amount = hasAmount ? parsedAmount : 1;
const fromIndex = hasAmount ? 1 : 0;

assertInfo(args.length >= fromIndex + 2, USAGE);
assert(amount >= 0, 'Amount must be non-negative.');

const from = args[fromIndex].toUpperCase();
const targets = args.slice(fromIndex + 1).map(code => code.toUpperCase());

let rateData = getRates(false);
assert(rateData !== null, 'Failed to fetch exchange rates.');

if (!hasAllCodes(rateData.rates, from, targets) && rateData.source !== 'currency-api') {
	const fallbackData = fetchFallback();
	if (fallbackData && typeof fallbackData.rates[from] === 'number') {
		const resolvesMissing = typeof rateData.rates[from] !== 'number' ||
			targets.some(code => typeof rateData.rates[code] !== 'number' && typeof fallbackData.rates[code] === 'number');
		if (resolvesMissing) {
			rateData = fallbackData;
		}
	}
}

const rates = rateData.rates;
assert(typeof rates[from] === 'number', `Unknown currency: ${from}`);

const isUnitRate = amount === 1;
const lines = [];

for (const to of targets) {
	if (typeof rates[to] !== 'number') {
		if (targets.length === 1) {
			assert(false, `Unknown currency: ${to}`);
		}
		console.error(`Unknown currency: ${to}`);
		continue;
	}

	const converted = (rates[to] / rates[from]) * amount;
	lines.push(`${amount} ${from} = ${formatValue(converted, isUnitRate)} ${to}`);
}

if (lines.length > 0) {
	if (rateData.stale) {
		lines.push(`(offline - using cached rates from ${rateData.updated || 'earlier'})`);
	}
	console.log(lines.join('\n'));
}
