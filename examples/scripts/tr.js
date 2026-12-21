/// provides: argumentCompletion

const NATIVE_LANG = 'pl';
const SECONDARY_LANG = 'en';

const PRIMARY_BASE_URL = 'https://translate.googleapis.com/translate_a/single';
const SECONDARY_BASE_URL = 'https://clients5.google.com/translate_a/single';
const FALLBACK_BASE_URL = 'https://clients5.google.com/translate_a/t';
const USER_AGENT = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

const MAX_ALTERNATIVES = 4;
const CACHE_TTL_MS = 10 * 60 * 1000;
const MAX_CACHE_ENTRIES = 64;
const ENDPOINT_COOLDOWN_MS = 5 * 60 * 1000;
const CONNECT_TIMEOUT_SECONDS = 5;
const REQUEST_TIMEOUT_SECONDS = 10;

const USAGE = [
	'Usages:',
	' - tr <text...>               auto-translate (auto->pl, auto->en, pl->en, en->pl)',
	' - tr :<to> <text...>         translate from detected language to <to> (e.g. tr :es hello)',
	' - tr <from>:<to> <text...>   translate between explicit languages (e.g. tr pl:de pies)'
].join('\n');

const COMMON_LANGUAGES = [
	'pl', 'en', 'de', 'es', 'fr', 'it', 'pt', 'nl', 'ru', 'uk',
	'cs', 'sk', 'sv', 'no', 'da', 'fi', 'hu', 'ro', 'bg', 'hr',
	'sl', 'sr', 'lt', 'lv', 'et', 'el', 'tr', 'ar', 'he', 'hi',
	'ja', 'ko', 'zh', 'zh_cn', 'zh_tw', 'vi', 'th', 'id'
];

const QUICK_COMPLETIONS = [
	':de', ':en', ':es', ':fr', ':it', ':ja', ':pl', ':uk',
	'en:pl', 'pl:en'
];

if (argToComplete) {
	if (argToComplete === '-noargs') {
		return QUICK_COMPLETIONS;
	}

	const lower = argToComplete.toLowerCase();
	if (lower.startsWith(':')) {
		const targetPrefix = lower.substring(1);
		const matches = COMMON_LANGUAGES
			.filter(lang => lang.toLowerCase().startsWith(targetPrefix))
			.map(lang => `:${lang}`);
		return matches.length > 0 ? matches : null;
	}

	const colonIdx = lower.indexOf(':');
	if (colonIdx > 0) {
		const fromPart = lower.substring(0, colonIdx);
		const toPrefix = lower.substring(colonIdx + 1);
		if (/^[a-z]{2,4}(?:_[a-z]{2,4})?$/.test(fromPart)) {
			const matches = COMMON_LANGUAGES
				.filter(lang => lang.toLowerCase() !== fromPart && lang.toLowerCase().startsWith(toPrefix))
				.map(lang => `${fromPart}:${lang}`);
			return matches.length > 0 ? matches : null;
		}
	}

	return null;
}

assertInfo(args && args.length > 0, USAGE);

function normalizeLangCode(code) {
	if (!code) {
		return '';
	}
	const trimmed = String(code).trim().replace(/_/g, '-');
	if (!trimmed) {
		return '';
	}
	const parts = trimmed.split('-');
	if (parts.length === 2) {
		return `${parts[0].toLowerCase()}-${parts[1].toUpperCase()}`;
	}
	return trimmed.toLowerCase();
}

function parseExplicitSpec(token) {
	if (typeof token !== 'string') {
		return null;
	}
	const match = /^([a-zA-Z]{2,4}(?:[-_][a-zA-Z]{2,4})?)?:([a-zA-Z]{2,4}(?:[-_][a-zA-Z]{2,4})?)$/.exec(token);
	if (!match) {
		return null;
	}
	const from = match[1] ? normalizeLangCode(match[1]) : 'auto';
	const to = normalizeLangCode(match[2]);
	if (!to || to === 'auto') {
		return null;
	}
	return { from, to };
}

function getState() {
	if (!globalThis.__trState || typeof globalThis.__trState !== 'object') {
		globalThis.__trState = {
			httpClient: null,
			primaryBlockedUntil: 0,
			secondaryBlockedUntil: 0,
			cache: new Map()
		};
	}
	return globalThis.__trState;
}

function getHttpClient(state) {
	if (!state.httpClient) {
		const HttpClient = Java.type('java.net.http.HttpClient');
		const Redirect = Java.type('java.net.http.HttpClient$Redirect');
		const Duration = Java.type('java.time.Duration');
		state.httpClient = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
			.followRedirects(Redirect.NORMAL)
			.build();
	}
	return state.httpClient;
}

function shouldUseUtilsRequest() {
	if (typeof Utils === 'undefined' || !Utils || typeof Utils.requestUrl !== 'function') {
		return false;
	}
	if (typeof Java === 'undefined' || !Java || typeof Java.isJavaObject !== 'function') {
		return true;
	}
	return !Java.isJavaObject(Utils);
}

function buildPrimaryUrl(from, to, text) {
	return `${PRIMARY_BASE_URL}?client=gtx&sl=${encodeURIComponent(from)}&tl=${encodeURIComponent(to)}&hl=${encodeURIComponent(NATIVE_LANG)}&dt=t&dt=bd&dt=qca&dj=1&q=${encodeURIComponent(text)}`;
}

function buildSecondaryUrl(from, to, text) {
	return `${SECONDARY_BASE_URL}?client=dict-chrome-ex&sl=${encodeURIComponent(from)}&tl=${encodeURIComponent(to)}&hl=${encodeURIComponent(NATIVE_LANG)}&dt=t&dt=bd&dt=qca&dj=1&q=${encodeURIComponent(text)}`;
}

function buildFallbackUrl(from, to, text) {
	return `${FALLBACK_BASE_URL}?client=dict-chrome-ex&sl=${encodeURIComponent(from)}&tl=${encodeURIComponent(to)}&hl=${encodeURIComponent(NATIVE_LANG)}&q=${encodeURIComponent(text)}`;
}

function fetchUrls(urls, state) {
	if (urls.length === 0) {
		return [];
	}

	if (shouldUseUtilsRequest()) {
		return urls.map(url => {
			try {
				const body = Utils.requestUrl(url);
				if (body === null || body === undefined) {
					return { ok: false, status: 0, body: null };
				}
				return { ok: true, status: 200, body: String(body) };
			}
			catch (e) {
				return { ok: false, status: 0, body: null };
			}
		});
	}

	const client = getHttpClient(state);
	const URI = Java.type('java.net.URI');
	const HttpRequest = Java.type('java.net.http.HttpRequest');
	const BodyHandlers = Java.type('java.net.http.HttpResponse$BodyHandlers');
	const StandardCharsets = Java.type('java.nio.charset.StandardCharsets');
	const Duration = Java.type('java.time.Duration');
	const TimeUnit = Java.type('java.util.concurrent.TimeUnit');

	const bodyHandler = BodyHandlers.ofString(StandardCharsets.UTF_8);
	const timeout = Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS);

	const futures = urls.map(url => {
		try {
			const req = HttpRequest.newBuilder(URI.create(url))
				.timeout(timeout)
				.header('User-Agent', USER_AGENT)
				.header('Accept', 'application/json')
				.GET()
				.build();
			return client.sendAsync(req, bodyHandler);
		}
		catch (e) {
			return null;
		}
	});

	return futures.map(future => {
		if (!future) {
			return { ok: false, status: 0, body: null };
		}
		try {
			const resp = future.get(REQUEST_TIMEOUT_SECONDS + 2, TimeUnit.SECONDS);
			const status = resp.statusCode();
			return {
				ok: status >= 200 && status < 300,
				status,
				body: status >= 200 && status < 300 ? String(resp.body()) : null
			};
		}
		catch (e) {
			try {
				future.cancel(true);
			}
			catch (ignored) { }
			return { ok: false, status: 0, body: null };
		}
	});
}

function parseRichResponse(raw, spec) {
	if (!raw) {
		return null;
	}
	try {
		const data = JSON.parse(raw);
		if (!data || !Array.isArray(data.sentences)) {
			return null;
		}

		const text = data.sentences
			.filter(s => s && typeof s.trans === 'string')
			.map(s => s.trans)
			.join('')
			.trim();

		const effectiveFrom = normalizeLangCode(data.src || spec.from);
		let confidence = null;
		if (typeof data.confidence === 'number' && Number.isFinite(data.confidence)) {
			confidence = data.confidence;
		}
		else if (data.ld_result && Array.isArray(data.ld_result.srclangs_confidences) &&
			typeof data.ld_result.srclangs_confidences[0] === 'number') {
			confidence = data.ld_result.srclangs_confidences[0];
		}

		let spell = '';
		if (data.spell && typeof data.spell.spell_res === 'string') {
			spell = data.spell.spell_res.replace(/<[^>]*>/g, '').trim();
		}

		const dict = [];
		const baseForms = [];
		if (Array.isArray(data.dict)) {
			for (const entry of data.dict) {
				if (!entry) {
					continue;
				}
				if (typeof entry.base_form === 'string' && entry.base_form.trim()) {
					baseForms.push(entry.base_form.trim());
				}
				const terms = [];
				if (Array.isArray(entry.terms)) {
					for (const term of entry.terms) {
						if (typeof term === 'string' && term.trim()) {
							terms.push(term.trim());
						}
					}
				}
				else if (Array.isArray(entry.entry)) {
					for (const item of entry.entry) {
						if (item && typeof item.word === 'string' && item.word.trim()) {
							terms.push(item.word.trim());
						}
					}
				}
				if (terms.length > 0) {
					dict.push({ pos: entry.pos || '', terms });
				}
			}
		}

		return {
			requestedFrom: spec.from,
			effectiveFrom,
			to: spec.to,
			text,
			confidence,
			spell,
			baseForms,
			dict,
			hasMetadata: true
		};
	}
	catch (e) {
		return null;
	}
}

function parseFallbackResponse(raw, spec) {
	if (!raw) {
		return null;
	}
	try {
		const data = JSON.parse(raw);
		if (!Array.isArray(data) || data.length === 0) {
			return null;
		}

		const parts = [];
		let detected = null;
		for (const item of data) {
			if (typeof item === 'string') {
				parts.push(item);
			}
			else if (Array.isArray(item) && typeof item[0] === 'string') {
				parts.push(item[0]);
				if (!detected && typeof item[1] === 'string' && item[1].trim()) {
					detected = item[1].trim();
				}
			}
		}

		const text = parts.join('').trim();
		const effectiveFrom = normalizeLangCode(detected || spec.from);

		return {
			requestedFrom: spec.from,
			effectiveFrom,
			to: spec.to,
			text,
			confidence: null,
			spell: '',
			baseForms: [],
			dict: [],
			hasMetadata: false
		};
	}
	catch (e) {
		return null;
	}
}

function makeCacheKey(from, to, text) {
	return `${from}|${to}|${text}`;
}

function readCached(state, spec, text) {
	const key = makeCacheKey(spec.from, spec.to, text);
	const entry = state.cache.get(key);
	if (!entry) {
		return null;
	}
	if (entry.expiresAt <= Date.now()) {
		state.cache.delete(key);
		return null;
	}
	return entry.value;
}

function writeCached(state, spec, text, value) {
	if (!value) {
		return;
	}
	const key = makeCacheKey(spec.from, spec.to, text);
	if (state.cache.has(key)) {
		state.cache.delete(key);
	}
	else if (state.cache.size >= MAX_CACHE_ENTRIES) {
		const oldestKey = state.cache.keys().next().value;
		state.cache.delete(oldestKey);
	}
	state.cache.set(key, {
		expiresAt: Date.now() + CACHE_TTL_MS,
		value
	});
}

function runEndpointTier(pendingIndices, specs, text, state, useMockUtils, buildUrl, parseResponse, blockedProp) {
	if (pendingIndices.length === 0) {
		return [];
	}

	const now = Date.now();
	if (!useMockUtils && blockedProp && state[blockedProp] > now) {
		return pendingIndices;
	}

	const urls = pendingIndices.map(idx => buildUrl(specs[idx].from, specs[idx].to, text));
	const responses = fetchUrls(urls, state);
	const remaining = [];
	let rateLimited = false;

	for (let i = 0; i < pendingIndices.length; i++) {
		const idx = pendingIndices[i];
		const resp = responses[i];
		if (resp && (resp.status === 429 || resp.status === 503)) {
			rateLimited = true;
		}
		const parsed = resp && resp.ok ? parseResponse(resp.body, specs[idx]) : null;
		if (parsed) {
			specs[idx].__resolved = parsed;
			if (!useMockUtils) {
				writeCached(state, specs[idx], text, parsed);
			}
		}
		else {
			remaining.push(idx);
		}
	}

	if (rateLimited && !useMockUtils && blockedProp) {
		state[blockedProp] = Date.now() + ENDPOINT_COOLDOWN_MS;
	}

	return remaining;
}

function translateBatch(specs, text, state) {
	const results = new Array(specs.length).fill(null);
	let pendingIndices = [];
	const useMockUtils = shouldUseUtilsRequest();

	for (let i = 0; i < specs.length; i++) {
		specs[i].__resolved = null;
		const cached = useMockUtils ? null : readCached(state, specs[i], text);
		if (cached) {
			results[i] = cached;
		}
		else {
			pendingIndices.push(i);
		}
	}

	if (pendingIndices.length === 0) {
		return results;
	}

	pendingIndices = runEndpointTier(
		pendingIndices, specs, text, state, useMockUtils,
		buildPrimaryUrl, parseRichResponse, 'primaryBlockedUntil'
	);
	pendingIndices = runEndpointTier(
		pendingIndices, specs, text, state, useMockUtils,
		buildSecondaryUrl, parseRichResponse, 'secondaryBlockedUntil'
	);
	runEndpointTier(
		pendingIndices, specs, text, state, useMockUtils,
		buildFallbackUrl, parseFallbackResponse, null
	);

	for (let i = 0; i < specs.length; i++) {
		if (!results[i] && specs[i].__resolved) {
			results[i] = specs[i].__resolved;
		}
		delete specs[i].__resolved;
	}

	return results;
}

function normalizeExact(str) {
	return String(str || '')
		.toLowerCase()
		.replace(/\s+/g, ' ')
		.trim()
		.replace(/^[\s.,!?;:'"()[\]«»„”–—-]+|[\s.,!?;:'"()[\]«»„”–—-]+$/g, '');
}

function normalizeAscii(str) {
	return normalizeExact(str)
		.replace(/ł/g, 'l')
		.replace(/đ/g, 'd')
		.replace(/ø/g, 'o')
		.replace(/ß/g, 'ss')
		.normalize('NFD')
		.replace(/[\u0300-\u036f]/g, '');
}

function hasAnyLetter(str) {
	return /\p{L}/u.test(str);
}

function hasLatinLetter(str) {
	return /[A-Za-z\u00C0-\u024F\u1E00-\u1EFF]/.test(str);
}

function hasPolishSpecificDiacritics(str) {
	return /[ąćęłńśźżĄĆĘŁŃŚŹŻ]/.test(str);
}

function stripAddedEndPunctuation(candidate, inputText) {
	let cleaned = String(candidate || '').trim();
	const inputEndsWithPunct = /[.!?]$/.test(String(inputText || '').trim());
	if (!inputEndsWithPunct) {
		cleaned = cleaned.replace(/[.!?]+$/, '').trim();
	}
	return cleaned;
}

function extractCorrection(item, inputText) {
	if (!item) {
		return null;
	}

	const inputNormExact = normalizeExact(inputText);
	const inputNormAscii = normalizeAscii(inputText);
	const inputHasLatin = hasLatinLetter(inputText);

	if (item.spell) {
		const spellClean = stripAddedEndPunctuation(item.spell, inputText);
		if (spellClean &&
			normalizeExact(spellClean) !== inputNormExact &&
			(!inputHasLatin || hasLatinLetter(spellClean))) {
			return spellClean;
		}
	}

	if (Array.isArray(item.baseForms) && item.baseForms.length > 0) {
		for (const rawBase of item.baseForms) {
			const baseClean = stripAddedEndPunctuation(rawBase, inputText);
			if (!baseClean) {
				continue;
			}
			if (normalizeAscii(baseClean) === inputNormAscii &&
				normalizeExact(baseClean) !== inputNormExact) {
				return baseClean;
			}
		}
	}

	return null;
}

function extractAlternatives(dict, mainText, inputText) {
	if (!Array.isArray(dict) || dict.length === 0) {
		return [];
	}

	const seen = new Set();
	const normMain = normalizeExact(mainText);
	const normInput = normalizeExact(inputText);
	if (normMain) {
		seen.add(normMain);
	}
	if (normInput) {
		seen.add(normInput);
	}

	const selected = [];
	const overflow = [];

	for (const group of dict) {
		if (!group || !Array.isArray(group.terms)) {
			continue;
		}
		let pickedInGroup = 0;
		for (const term of group.terms) {
			const norm = normalizeExact(term);
			if (!norm || seen.has(norm)) {
				continue;
			}
			seen.add(norm);
			if (pickedInGroup < 2 && selected.length < MAX_ALTERNATIVES) {
				selected.push(term);
				pickedInGroup++;
			}
			else {
				overflow.push(term);
			}
		}
	}

	for (const term of overflow) {
		if (selected.length >= MAX_ALTERNATIVES) {
			break;
		}
		selected.push(term);
	}

	return selected;
}

function tokenizeWords(str) {
	return normalizeAscii(str)
		.split(/[^a-z0-9]+/)
		.filter(token => token.length >= 3);
}

function hasUntranslatedWordLeakage(inputText, translatedText) {
	const inputWords = tokenizeWords(inputText);
	if (inputWords.length < 2) {
		return false;
	}
	const outputWordSet = new Set(tokenizeWords(translatedText));
	if (outputWordSet.size === 0) {
		return false;
	}
	let leaked = 0;
	for (const word of inputWords) {
		if (outputWordSet.has(word)) {
			leaked++;
		}
	}
	return leaked > 0 && (leaked / inputWords.length) >= 0.4;
}

function isBasicUsable(res, input, isSingleWord, allowSameExactIfDict) {
	if (!res || !res.text) {
		return false;
	}
	if (res.effectiveFrom && res.effectiveFrom === res.to) {
		return false;
	}

	const sameExact = normalizeExact(res.text) === normalizeExact(input);
	const sameAscii = normalizeAscii(res.text) === normalizeAscii(input);
	const distinctAlts = extractAlternatives(res.dict, res.text, input);

	if (sameExact) {
		return Boolean(allowSameExactIfDict && isSingleWord && distinctAlts.length > 0);
	}
	if (sameAscii) {
		return distinctAlts.length > 0;
	}
	return true;
}

function collectCorrectionLines(items, inputText, extraCorrections) {
	const lines = [];
	const seen = new Set();

	function addCorrection(lang, corrected) {
		if (!corrected) {
			return;
		}
		const clean = stripAddedEndPunctuation(corrected, inputText);
		if (!clean || normalizeExact(clean) === normalizeExact(inputText)) {
			return;
		}
		const key = `${lang || ''}|${normalizeExact(clean)}`;
		if (seen.has(key)) {
			return;
		}
		seen.add(key);
		const prefix = lang ? `${lang}: ` : '';
		lines.push(`${prefix}${inputText} \u2192 ${clean}`);
	}

	for (const item of items) {
		const correction = extractCorrection(item, inputText);
		if (correction) {
			addCorrection(item.effectiveFrom || item.requestedFrom, correction);
		}
	}

	if (Array.isArray(extraCorrections)) {
		for (const extra of extraCorrections) {
			if (extra && extra.corrected) {
				addCorrection(extra.lang, extra.corrected);
			}
		}
	}

	return lines;
}

function formatResults(items, input, isSingleWord, extraCorrections) {
	const lines = collectCorrectionLines(items, input, extraCorrections);
	const prefixes = items.map(item => `${item.effectiveFrom || item.requestedFrom} \u2192 ${item.to}`);
	const maxPrefixLen = prefixes.reduce((max, p) => Math.max(max, p.length), 0);

	for (let idx = 0; idx < items.length; idx++) {
		const item = items[idx];
		const prefix = prefixes[idx].padEnd(maxPrefixLen, ' ');
		let line = `${prefix}: ${item.text}`;
		if (isSingleWord) {
			const alts = extractAlternatives(item.dict, item.text, input);
			if (alts.length > 0) {
				line += ` (${alts.join(', ')})`;
			}
		}
		lines.push(line);
	}

	return lines;
}

function runExplicitTranslation(spec, text, state) {
	const batch = translateBatch([spec], text, state);
	const result = batch[0];
	assert(result !== null, 'Failed to contact translation service.');

	if (!result.text) {
		console.log(`No translation found for "${text}".`);
		return;
	}

	const isSingleWord = !/\s/.test(text);
	console.log(formatResults([result], text, isSingleWord, null).join('\n'));
}

function runAutoTranslation(text, state) {
	const isSingleWord = !/\s/.test(text);
	const nonLatinOnly = hasAnyLetter(text) && !hasLatinLetter(text);
	const skipEnToPl = nonLatinOnly || hasPolishSpecificDiacritics(text);
	const skipPlToEn = nonLatinOnly;

	const stage1Specs = [{ from: 'auto', to: NATIVE_LANG, kind: 'autoPl' }];
	if (!skipPlToEn) {
		stage1Specs.push({ from: NATIVE_LANG, to: SECONDARY_LANG, kind: 'plEn' });
	}
	if (!skipEnToPl) {
		stage1Specs.push({ from: SECONDARY_LANG, to: NATIVE_LANG, kind: 'enPl' });
	}
	if (nonLatinOnly) {
		stage1Specs.push({ from: 'auto', to: SECONDARY_LANG, kind: 'autoEn' });
	}

	const stage1Results = translateBatch(stage1Specs, text, state);
	const byKind = {
		autoPl: null,
		autoEn: null,
		plEn: null,
		enPl: null
	};

	for (let i = 0; i < stage1Specs.length; i++) {
		byKind[stage1Specs[i].kind] = stage1Results[i];
	}

	let detectedLang = byKind.autoPl && byKind.autoPl.effectiveFrom && byKind.autoPl.effectiveFrom !== 'auto'
		? byKind.autoPl.effectiveFrom
		: null;

	if (!nonLatinOnly && detectedLang !== NATIVE_LANG && detectedLang !== SECONDARY_LANG) {
		const autoEnFrom = detectedLang || 'auto';
		const stage2 = translateBatch([{ from: autoEnFrom, to: SECONDARY_LANG, kind: 'autoEn' }], text, state);
		byKind.autoEn = stage2[0];
		if (!detectedLang && byKind.autoEn && byKind.autoEn.effectiveFrom && byKind.autoEn.effectiveFrom !== 'auto') {
			detectedLang = byKind.autoEn.effectiveFrom;
		}
	}

	const anySucceeded = Boolean(byKind.autoPl || byKind.autoEn || byKind.plEn || byKind.enPl);
	assert(anySucceeded, 'Failed to contact translation service.');

	const detectedConfidence = (byKind.autoPl && typeof byKind.autoPl.confidence === 'number')
		? byKind.autoPl.confidence
		: (byKind.autoEn && typeof byKind.autoEn.confidence === 'number' ? byKind.autoEn.confidence : null);

	let autoPl = isBasicUsable(byKind.autoPl, text, isSingleWord, true) ? byKind.autoPl : null;
	let autoEn = isBasicUsable(byKind.autoEn, text, isSingleWord, true) ? byKind.autoEn : null;

	const rawPlEn = isBasicUsable(byKind.plEn, text, isSingleWord, detectedLang === NATIVE_LANG) ? byKind.plEn : null;
	const rawEnPl = isBasicUsable(byKind.enPl, text, isSingleWord, detectedLang === SECONDARY_LANG) ? byKind.enPl : null;

	const anyAutoUsable = Boolean(autoPl || autoEn);

	function filterForced(candidate, otherCandidate) {
		if (!candidate) {
			return null;
		}
		if (!detectedLang || candidate.effectiveFrom === detectedLang) {
			return candidate;
		}

		const sameTargetAuto = candidate.to === NATIVE_LANG ? autoPl : autoEn;
		if (sameTargetAuto && normalizeExact(sameTargetAuto.text) === normalizeExact(candidate.text)) {
			if (candidate.dict.length === 0) {
				return null;
			}
			if (detectedConfidence !== null && detectedConfidence >= 0.6) {
				const sameCorrectionEcho = Boolean(
					extractCorrection(candidate, text) &&
					autoPl &&
					normalizeExact(autoPl.text) === normalizeExact(extractCorrection(candidate, text))
				);
				if (!sameCorrectionEcho) {
					return null;
				}
			}
		}

		if (candidate.hasMetadata) {
			if (isSingleWord) {
				if (candidate.dict.length === 0) {
					const otherHasDict = Boolean(otherCandidate && otherCandidate.dict.length > 0);
					if (anyAutoUsable || otherHasDict) {
						return null;
					}
				}
			}
			else if (candidate.dict.length === 0 && anyAutoUsable) {
				if (detectedConfidence === null || detectedConfidence >= 0.75 || hasUntranslatedWordLeakage(text, candidate.text)) {
					return null;
				}
			}
		}
		else {
			if (!isSingleWord && anyAutoUsable) {
				return null;
			}
			if (anyAutoUsable && hasUntranslatedWordLeakage(text, candidate.text)) {
				return null;
			}
		}

		return candidate;
	}

	const plEn = filterForced(rawPlEn, rawEnPl);
	const enPl = filterForced(rawEnPl, rawPlEn);

	// Drop bogus third-language auto->pl when it only echoed a misspelled Polish word's corrected spelling (e.g. samohod: uk->pl "samochód")
	const plCorrection = extractCorrection(plEn, text);
	if (autoPl && plCorrection &&
		autoPl.effectiveFrom !== NATIVE_LANG &&
		autoPl.dict.length === 0 &&
		normalizeExact(autoPl.text) === normalizeExact(plCorrection)) {
		autoPl = null;
	}

	// Filter noisy low-confidence or broken third-language auto detections when PL/EN matched strongly
	const hasStrongPlEn = Boolean((plEn && plEn.dict.length > 0) || (enPl && enPl.dict.length > 0));
	if (detectedLang && detectedLang !== NATIVE_LANG && detectedLang !== SECONDARY_LANG && hasStrongPlEn) {
		if (detectedConfidence !== null && detectedConfidence < 0.45) {
			autoPl = null;
			autoEn = null;
		}
		else if (autoPl && !autoEn && autoPl.dict.length === 0) {
			autoPl = null;
		}
	}

	// Deduplicate by (effectiveFrom, to), keeping richer dictionary entries
	const orderedRaw = [];
	if (detectedLang === SECONDARY_LANG) {
		orderedRaw.push(autoPl, enPl, plEn, autoEn);
	}
	else if (detectedLang === NATIVE_LANG) {
		orderedRaw.push(plEn, autoEn, enPl, autoPl);
	}
	else {
		orderedRaw.push(plEn, enPl, autoPl, autoEn);
	}

	const byPair = new Map();
	for (const item of orderedRaw) {
		if (!item) {
			continue;
		}
		const pairKey = `${item.effectiveFrom}->${item.to}`;
		const existing = byPair.get(pairKey);
		if (!existing) {
			byPair.set(pairKey, item);
		}
		else if (item.dict.length > existing.dict.length) {
			byPair.set(pairKey, item);
		}
	}

	// Deduplicate identical translations for the same target language (e.g., low-confidence sk->en vs pl->en)
	const finalItems = [];
	const byTargetAndText = new Map();
	for (const item of byPair.values()) {
		const dedupKey = `${item.to}|${normalizeExact(item.text)}`;
		const existingIdx = byTargetAndText.get(dedupKey);
		if (existingIdx === undefined) {
			byTargetAndText.set(dedupKey, finalItems.length);
			finalItems.push(item);
		}
		else {
			const existing = finalItems[existingIdx];
			if (item.dict.length > existing.dict.length) {
				finalItems[existingIdx] = item;
			}
		}
	}

	// Fallback diacritic correction when running without rich dict/spell metadata (e.g. minimal endpoint)
	const extraCorrections = [];
	if (!plCorrection && detectedLang === NATIVE_LANG && byKind.enPl && byKind.enPl.text) {
		const candidate = stripAddedEndPunctuation(byKind.enPl.text, text);
		if (candidate &&
			normalizeAscii(candidate) === normalizeAscii(text) &&
			normalizeExact(candidate) !== normalizeExact(text)) {
			extraCorrections.push({ lang: NATIVE_LANG, corrected: candidate });
		}
	}

	// If no translation differed (e.g. a proper noun missing diacritics like "gdansk" -> "Gdańsk"), still surface any spelling correction
	if (finalItems.length === 0 && extraCorrections.length === 0) {
		const rawCandidates = [byKind.plEn, byKind.autoPl, byKind.autoEn, byKind.enPl];
		for (const raw of rawCandidates) {
			const corr = extractCorrection(raw, text);
			if (corr) {
				extraCorrections.push({ lang: raw.effectiveFrom || raw.requestedFrom, corrected: corr });
				break;
			}
		}
	}

	if (finalItems.length === 0 && extraCorrections.length === 0) {
		console.log(`No translation found for "${text}".`);
		return;
	}

	console.log(formatResults(finalItems, text, isSingleWord, extraCorrections).join('\n'));
}

const explicitSpec = parseExplicitSpec(args[0]);
const words = explicitSpec ? args.slice(1) : args;
const text = words.join(' ').trim();

assertInfo(text.length > 0, USAGE);

const state = getState();
if (explicitSpec) {
	runExplicitTranslation(explicitSpec, text, state);
}
else {
	runAutoTranslation(text, state);
}
