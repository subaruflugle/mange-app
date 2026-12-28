// kone's progress server: the reading positions and the saved copy that belong to a kone account.
//
// The account itself, its plan, its pictures and its comments stay on the accounts server. This Worker asks
// that server who a token belongs to instead of keeping a second copy of anybody's password, so one account
// still works in both apps with the same plan, and nothing here can touch Koma's saved progress.
//
// A record belongs to the account's stable id, never to its username: changing the username on the accounts
// server must not move, strand or orphan anything here.

import { DurableObject } from "cloudflare:workers";

const DAY = 24 * 60 * 60 * 1000;
const CHUNK = 100 * 1024;
const MAX_PROGRESS = 8 * 1024 * 1024;
const SLOT = "tachibk";
// reading history: one record per work, newest first
const HISTORY_MAX = 2000; // records kept per account; the oldest go past this
const HISTORY_BULK = 200; // records accepted in one POST /api/history
const HISTORY_PAGE = 50; // records in one GET /api/history page
const HISTORY_PAGE_MAX = 100; // most a page may ask for
const TOMBSTONE_DAYS = 90; // how long a deleted record is remembered for other devices
const MIGRATE_PAGES = 40; // history pages taken from the accounts server in the one-time copy
// translation: the lines of one page, sent to the account's own Workers AI
const TRANSLATE_MAX_LINES = 60; // lines accepted in one request
const TRANSLATE_GAP_LINES = 10; // lines a provider left out that are asked for again, one by one
const TRANSLATE_GAP_BUDGET = 6000; // after this long, a line still empty is not offered to another provider
const TRANSLATE_MAX_TOKENS = 4096; // room for the answer
const TRANSLATE_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
const TRANSLATE_MODEL_AGAIN = "@cf/mistralai/mistral-small-3.1-24b-instruct";
const TRANSLATE_MODEL_SCOUT = "@cf/meta/llama-4-scout-17b-16e-instruct";
const TRANSLATE_MODEL_GLM = "@cf/zai-org/glm-4.7-flash";
// mo-ai is the account's other app: seven Workers AI models behind one signed-in API of its own.
const MOAI_URL = "https://mo-ai-api.adhm60160.workers.dev";
const MOAI_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
const GROQ_MODEL_AGAIN = "qwen/qwen3.8-27b";
const QUIET_MILLIS = 60000; // how long a service that is out of quota is left alone
let GEMINI_QUIET_UNTIL = 0;
const TRANSLATE_TIMEOUT = 2500; // the service the reader waits on: past this it is passed over
const SPARE_TIMEOUT = 6000; // the one spare, which is the last chance for the page, gets longer
// A page is not held for long: once this much of the chain is spent, it is answered with what it has.
const PAGE_BUDGET = 7000;
const DOWN_SPENT = 3 * 60000; // a service out of quota is not asked again for this long
const DOWN_DEAD = 30 * 60000; // a service that refuses its key or has no credit is left alone for this long
const DOWN_SLOW = 60000; // a service that failed or did not answer in time
// The Cloudflare models and mo-ai draw on one account's quota: when one is spent, they all are.
const CLOUDFLARE_GROUP = ["cf", "cfagain", "cfscout", "cfglm", "moai"];
const DOWN_UNTIL = {};
// One adapter per translation service. Adding another is one entry here and one method on the store; the order
// the chain asks them in lives in chain(), and a provider whose key is missing is never asked.
const PROVIDERS = {
	cf: (store, lines, lang, source) => store.viaCloudflare(lines, lang, source),
	cfagain: (store, lines, lang, source) => store.viaCloudflareModel(TRANSLATE_MODEL_AGAIN, lines, lang, source),
	cfscout: (store, lines, lang, source) => store.viaCloudflareModel(TRANSLATE_MODEL_SCOUT, lines, lang, source),
	cfglm: (store, lines, lang, source) => store.viaCloudflareModel(TRANSLATE_MODEL_GLM, lines, lang, source),
	moai: (store, lines, lang, source) => store.viaMoAi(lines, lang, source),
	tokenharbor: (store, lines, lang, source) => store.viaTokenHarbor(lines, lang, source),
	mistral: (store, lines, lang, source) => store.viaMistral(lines, lang, source),
	openrouter: (store, lines, lang, source) => store.viaOpenRouter(lines, lang, source),
	huggingface: (store, lines, lang, source) => store.viaHuggingFace(lines, lang, source),
	gemini: (store, lines, lang, source) => store.viaGemini(lines, lang, source),
	groq: (store, lines, lang, source) => store.viaGroq(lines, lang, source),
	groqagain: (store, lines, lang, source) =>
		store.viaOpenAi(
			"https://api.groq.com/openai/v1/chat/completions",
			String(store.env.GROQ_KEY || "").trim(),
			String(store.env.GROQ_MODEL_AGAIN || GROQ_MODEL_AGAIN).trim(),
			lines,
			lang,
			source,
		),
	mymemory: (store, lines, lang, source) => store.viaMyMemory(lines, lang, source),
	gtx: (store, lines, lang, source) => store.viaGtx(lines, lang, source),
};
const MYMEMORY_LINE_MAX = 480; // its own ceiling is 500 characters per request
// Chapters a day, for every paid plan. The admin account has no count at all. This is the number the plans screen
// shows as well, so the app and the server say the same thing.
const TRANSLATE_CHAPTERS = 5;
const TRANSLATE_SYSTEM =
	"You translate the dialogue of manga, manhwa and manhua pages. You are given the lines of one page in the page's original language, in reading order, as JSON: [{\"id\":1,\"text\":\"...\"}]. Translate every line into the target language the way a published manga reads: natural, short sentences that fit in a speech bubble, never word for word, no dialect and no explanation. Keep character names, place names and honorifics as they are, written in the target language's script. Never merge two lines into one and never split one line, and add nothing of your own. If a line is too broken to read, answer with an empty string for that id instead of guessing. Write only in the target language's own script, never mixing in the original language's characters. Answer with JSON only and no other text: [{\"id\":1,\"t\":\"...\"}] with the same ids you were given.";

export default {
	async fetch(request, env) {
		const url = new URL(request.url);
		if (url.pathname === "/internal/purge") {
			// Only the accounts server may call this: it is how a deleted account takes its data with it.
			if (!env.PROGRESS_KEY || request.headers.get("X-Progress-Key") !== env.PROGRESS_KEY) {
				return new Response("no", { status: 403 });
			}
			if (request.method !== "POST") return new Response("no", { status: 405 });
			const stub = env.STORE.get(env.STORE.idFromName("main"));
			return stub.fetch(request);
		}
		if (!url.pathname.startsWith("/api/")) return new Response("kone", { status: 200 });
		const stub = env.STORE.get(env.STORE.idFromName("main"));
		return stub.fetch(request);
	},
};

export class ProgressStore extends DurableObject {
	constructor(ctx, env) {
		super(ctx, env);
		this.env = env;
		this.s = ctx.storage;
	}

	async fetch(request) {
		try {
			return await this.route(request);
		} catch (e) {
			if (e instanceof HttpError) return json({ error: e.message }, e.status);
			return json({ error: "Server error" }, 500);
		}
	}

	async route(request) {
		const { pathname, searchParams } = new URL(request.url);
		const m = request.method;

		if (pathname === "/internal/purge" && m === "POST") {
			const { uid } = await body(request);
			return json({ ok: true, deleted: await this.purge(uid) });
		}

		// what this server can do, and how much it takes: no account, so no token needed
		if (pathname === "/api/sync" && m === "GET") return this.syncInfo();

		const who = await this.identify(request);
		// Everything below is about one account's own data, so it is keyed by the id the account server gave,
		// not by the name that account happens to use today.
		const key = who.id;
		await this.ensureMigrated(key, who.token);

		if (pathname === "/api/backup/tachibk" && m === "GET") return this.blobGet(key);
		if (pathname === "/api/backup/tachibk" && m === "PUT") return this.blobPut(key, await body(request));
		if (pathname === "/api/backup/tachibk" && m === "DELETE") return this.blobDelete(key);
		if (pathname === "/api/backup" && m === "GET") return this.listBackups(key);

		if (pathname === "/api/translate" && m === "POST") return this.translate(who, await body(request));

		if (pathname === "/api/history" && m === "GET") return this.listHistory(key, searchParams);
		if (pathname === "/api/history" && m === "PUT") return this.putHistory(key, null, await body(request));
		if (pathname === "/api/history" && m === "POST") return this.pushHistory(key, await body(request));
		if (pathname === "/api/history" && m === "DELETE") return this.clearHistory(key);
		const hm = pathname.match(/^\/api\/history\/(w[0-9a-f]{8,40})$/);
		if (hm && m === "GET") return this.getHistory(key, hm[1]);
		if (hm && m === "PUT") return this.putHistory(key, hm[1], await body(request));
		if (hm && m === "DELETE") return this.deleteHistory(key, hm[1]);

		throw new HttpError(404, "Not found");
	}

	// --- who is asking ---
	// The token is the accounts server's, and it stays the only thing that says who a person is. Asking it
	// costs one call, and it means a signed-out or deleted account stops working here at the same moment.

	async identify(request) {
		const auth = request.headers.get("Authorization") || "";
		const token = auth.startsWith("Bearer ") ? auth.slice(7).trim() : "";
		if (!token) throw new HttpError(401, "Sign in first");

		const base = String(this.env.ACCOUNTS_URL || "").replace(/\/+$/, "");
		if (!base) throw new HttpError(503, "No accounts server configured");

		let answer;
		try {
			answer = await fetch(base + "/api/me", {
				headers: { Authorization: "Bearer " + token, "X-Koma": "1" },
			});
		} catch (e) {
			throw new HttpError(503, "The accounts server could not be reached");
		}
		if (answer.status === 401) throw new HttpError(401, "Sign in again");
		if (!answer.ok) throw new HttpError(503, "The accounts server did not answer");
		const j = await answer.json().catch(() => ({}));
		const uid = String(j?.user?.uid || "").trim();
		if (!uid) throw new HttpError(503, "The accounts server does not hand out account ids yet");
		// the plan comes with the same answer, so a paid feature costs no second call
		return {
			id: uid,
			token,
			isAdmin: j?.user?.isAdmin === true,
			pro: j?.user?.pro === true,
			plan: String(j?.user?.proPlan || ""),
		};
	}

	// --- translation: a page's lines, translated by the account's own Workers AI ---
	// Yearly accounts and the admin account only, and the answer is the only thing that decides: the app hides
	// the button, but this is where the line is drawn.

	/**
	 * One key for one page in one language: a digest of the words themselves, in order. The block numbers are left
	 * out on purpose, because a page read twice can number its blocks differently and still be the same page.
	 */
	async pageKey(lang, lines) {
		const text = lang + "\u0001" + lines.map((l) => l.text).join("\u0001");
		const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
		const hex = Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
		return "tr:" + hex;
	}

	async translate(who, payload) {
		if (!(who.isAdmin || who.pro)) {
			console.log("translate: refused", JSON.stringify({ plan: who.plan, admin: who.isAdmin }));
			throw new HttpError(403, "A subscription translates");
		}

		const lang = clip(payload?.lang, 16);
		const source = clip(payload?.source, 24) || "unknown";
		const blocks = Array.isArray(payload?.blocks) ? payload.blocks : [];
		if (!lang || blocks.length === 0) {
			console.log("translate: nothing to translate", JSON.stringify({ lang, blocks: blocks.length }));
			throw new HttpError(400, "Nothing to translate");
		}
		if (blocks.length > TRANSLATE_MAX_LINES) throw new HttpError(413, "Too many lines");

		const lines = blocks
			.map((b, i) => ({ id: Number.isInteger(b?.id) ? b.id : i + 1, text: String(b?.text ?? "").trim().slice(0, 600) }))
			.filter((l) => l.text.length > 0);
		// Two lines with the same number would share one answer, and one bubble would get the other's words.
		const used = new Set();
		for (const l of lines) {
			while (used.has(l.id)) l.id += 1000;
			used.add(l.id);
		}
		console.log("translate: asked", JSON.stringify({ lang, source, blocks: blocks.length, lines: lines.length }));
		if (lines.length === 0) throw new HttpError(400, "Nothing to translate");

		// The same page comes back again and again: the reader turns away and returns, or opens the chapter a
		// second time on the same phone, or reads it on another one. The words are the same words, so they are
		// kept under a key made of the words themselves and given back without asking a provider, and without
		// counting a chapter: a chapter already read opens at once.
		const pageId = await this.pageKey(lang, lines);
		const kept = await this.s.get(pageId);
		if (kept && Array.isArray(kept.t) && kept.t.length === lines.length) {
			console.log("translate: kept", JSON.stringify({ lang, lines: lines.length }));
			return json({
				ok: true,
				provider: kept.p || "kept",
				cached: true,
				translations: lines.map((l, i) => ({ id: l.id, t: kept.t[i] || "" })),
			});
		}

		// The admin account translates without a count; a subscription has five chapters a day, and no more. A
		// chapter is counted once however many of its pages are translated.
		const chapter = clip(payload?.chapter, 64) || "";
		if (!who.isAdmin) {
			const seen = await this.chaptersToday(who.id);
			if (chapter && !seen.includes(chapter) && seen.length >= TRANSLATE_CHAPTERS) {
				console.log("translate: out of chapters", JSON.stringify({ seen: seen.length, chapter }));
				throw new HttpError(429, "No translation left today");
			}
		}

		// One provider after another: a spent quota, a refused key or a dead host is a reason to move on, not to fail.
		const began = Date.now();
		const trouble = [];
		for (const name of this.chain()) {
			const ask = PROVIDERS[name];
			if (!ask) continue;
			// The reader is waiting on this page: a provider that has not answered yet does not get to hold it.
			if (trouble.length && Date.now() - began > PAGE_BUDGET) {
				trouble.push(name + ": page out of time");
				break;
			}
			try {
				const done = await ask(this, lines, lang, source);
				if (done && done.translations.some((t) => t.t)) {
					this.noteUp(name);
					if (trouble.length) console.log("translate: fell back", JSON.stringify({ provider: name, trouble }));
					// A long answer is sometimes cut short: the lines it left empty are asked for on their own,
					// so a bubble never keeps the words the page was printed with.
					const filled = await this.fillGaps(done.translations, lines, lang, source, name);
					await this.countChapter(who, chapter);
					// Kept after the answer is made, so the next ask for this page is answered here instead.
					await this.s.put(pageId, { p: name, t: filled.map((t) => t.t || "") });
					const got = filled.filter((t) => t.t).length;
					console.log(
						"translate: done " +
							JSON.stringify({ provider: name, lines: got, of: filled.length, ms: Date.now() - began }),
					);
					return json({ ok: true, provider: name, translations: filled });
				}
				trouble.push(name + ": nothing usable");
			} catch (e) {
				trouble.push(name + ": " + (e?.message || "failed"));
				this.noteDown(name, e?.message);
			}
		}
		console.log("translate: no provider answered", JSON.stringify({ lang, source, lines: lines.length, trouble }));
		throw new HttpError(503, "Translation is not available right now");
	}

	// The order the page is offered to: Cloudflare first because it reads the whole page at once, then the free
	// spares. A provider is only in the chain when the server holds what it needs.
	chain() {
		return this.alive(this.fullChain());
	}

	// The services that are worth asking now. A service that was out of quota a moment ago is skipped, so a page is
	// not held up by fourteen refusals in a row; when every one of them is down they are all asked again.
	alive(names) {
		const now = Date.now();
		const up = names.filter((name) => !(DOWN_UNTIL[name] > now));
		return up.length ? up : names;
	}

	noteDown(name, why) {
		const text = String(why || "");
		let wait = DOWN_SLOW;
		if (/no key|no token|no source/i.test(text)) return;
		if (/\b(401|402|403)\b|no credit|no model/i.test(text)) wait = DOWN_DEAD;
		else if (/\b429\b|quota|rate/i.test(text)) wait = DOWN_SPENT;
		// Every model on the Cloudflare account answers through the same quota, which reaches us as a bare 502.
		const group = CLOUDFLARE_GROUP.includes(name) && wait !== DOWN_DEAD ? CLOUDFLARE_GROUP : [name];
		for (const member of group) DOWN_UNTIL[member] = Date.now() + wait;
	}

	noteUp(name) {
		delete DOWN_UNTIL[name];
	}

	fullChain() {
		return [
			"groq",
			"gemini",
		];
	}

	// Lines the provider left empty, asked for one at a time. A handful at most, so a slow answer cannot hold
	// the page for long, and each one gets the provider's whole attention.
	async fillGaps(translations, lines, lang, source, name) {
		const empty = translations.filter((t) => !t.t);
		if (!empty.length) return translations;
		const filled = new Map();
		const asked = new Map(lines.map((line) => [line.id, line]));
		// The provider that answered the page goes first, then the others in the chain: a line it refused twice
		// is not left in its original words while another provider could still translate it.
		const order = [name, ...this.chain().filter((other) => other !== name)];
		// A page is not held for long over one stubborn line: no new provider is tried after this.
		const until = Date.now() + TRANSLATE_GAP_BUDGET;
		await Promise.all(
			empty.slice(0, TRANSLATE_GAP_LINES).map(async (row) => {
				const line = asked.get(row.id) || { id: row.id, text: "" };
				for (const provider of order) {
					const ask = PROVIDERS[provider];
					if (!ask) continue;
					if (provider !== name && Date.now() > until) return;
					try {
						const one = await ask(this, [line], lang, source);
						const said = one?.translations?.find((t) => t.id === line.id);
						if (said && said.t) {
							filled.set(line.id, said.t);
							return;
						}
					} catch (e) {
						console.log(
							"translate: gap still empty",
							JSON.stringify({ id: line.id, provider, why: e?.message || "failed" }),
						);
					}
				}
			}),
		);
		return translations.map((t) => ({ id: t.id, t: t.t || filled.get(t.id) || "" }));
	}

	// The chapters translated today, kept per account so a new day starts fresh.
	async chaptersToday(uid) {
		const seen = await this.s.get(dayKey(uid));
		return Array.isArray(seen) ? seen : [];
	}

	async countChapter(who, chapter) {
		if (who.isAdmin || !chapter) return;
		const key = dayKey(who.id);
		const seen = await this.chaptersToday(who.id);
		if (seen.includes(chapter)) return;
		await this.s.put(key, [...seen, chapter].slice(-40), { expirationTtl: 2 * 24 * 60 * 60 });
	}

	// Cloudflare takes the whole page in one request, so the lines are translated with their neighbours in view.
	async viaCloudflare(lines, lang, source) {
		const question = "source language: " + source + "\ntarget language: " + lang + "\n" + JSON.stringify(lines);
		let answer = await this.ask(TRANSLATE_SYSTEM, question);
		let translations = readTranslations(answer, lines);
		if (!translations.some((t) => t.t)) {
			// The model answered something that was not the JSON it was asked for. The other model on the same
			// account is asked before the page is offered to a different service.
			answer = await this.askOther(TRANSLATE_SYSTEM, question);
			translations = readTranslations(answer, lines);
		}
		const bad = translations.filter((t) => t.t && foreignScript(t.t, lang));
		if (bad.length) {
			// The model sometimes leaves a word of the original language inside the answer. One more go, those lines only.
			const retry = await this.ask(
				TRANSLATE_SYSTEM + " Write the answer again in the target language only.",
				"source language: " + source + "\ntarget language: " + lang + "\n" +
					JSON.stringify(lines.filter((l) => bad.some((b) => b.id === l.id))),
			);
			const fixed = new Map(readTranslations(retry, lines).map((t) => [t.id, t.t]));
			translations = translations.map((t) => {
				const again = fixed.get(t.id) || "";
				return again && !foreignScript(again, lang) ? { id: t.id, t: again } : t;
			});
		}
		return { translations };
	}

	// Gemini reads the page in one request, the way Cloudflare does. The key and the model are the server's, and
	// without the key this provider is passed over.
	// mo-ai answers on its own shape: one signed-in request per page, and the text is under "answer".
	async viaMoAi(lines, lang, source) {
		const token = String(this.env.MOAI_TOKEN || "").trim();
		if (!token) throw new Error("no token");
		const base = String(this.env.MOAI_URL || MOAI_URL).replace(/\/+$/, "");
		const question = "source language: " + source + "\ntarget language: " + lang + "\n" + JSON.stringify(lines);
		const answer = await fetch(base + "/api/chat", {
			method: "POST",
			headers: { Authorization: "Bearer " + token, "Content-Type": "application/json" },
			body: JSON.stringify({
				model: String(this.env.MOAI_MODEL || MOAI_MODEL).trim(),
				noDraw: true,
				messages: [{ role: "user", content: TRANSLATE_SYSTEM + "\n\n" + question }],
			}),
			signal: AbortSignal.timeout(TRANSLATE_TIMEOUT),
		});
		// A spent day, a rate ceiling or a dead model is one more provider that did not answer this page.
		if (!answer.ok) throw new Error("HTTP " + answer.status);
		const j = await answer.json().catch(() => ({}));
		return { translations: readTranslations(String(j?.answer || ""), lines) };
	}

	// Token Harbor speaks the OpenAI shape, and its :free models cost nothing on a wallet that holds no money.
	async viaTokenHarbor(lines, lang, source) {
		return this.viaOpenAi(
			"https://tokenharbor.ai/v1/chat/completions",
			String(this.env.TOKENHARBOR_KEY || "").trim(),
			String(this.env.TOKENHARBOR_MODEL || "").trim(),
			lines,
			lang,
			source,
		);
	}

	async viaMistral(lines, lang, source) {
		return this.viaOpenAi(
			"https://api.mistral.ai/v1/chat/completions",
			String(this.env.MISTRAL_KEY || "").trim(),
			String(this.env.MISTRAL_MODEL || "mistral-small-latest").trim(),
			lines,
			lang,
			source,
		);
	}

	// OpenRouter's free models are picked by name, and the name belongs to the server's settings, not the code.
	async viaOpenRouter(lines, lang, source) {
		return this.viaOpenAi(
			"https://openrouter.ai/api/v1/chat/completions",
			String(this.env.OPENROUTER_KEY || "").trim(),
			String(this.env.OPENROUTER_MODEL || "").trim(),
			lines,
			lang,
			source,
		);
	}

	// Hugging Face answers on the same OpenAI shape through its router; the model is the server's choice.
	async viaHuggingFace(lines, lang, source) {
		return this.viaOpenAi(
			"https://router.huggingface.co/v1/chat/completions",
			String(this.env.HF_KEY || "").trim(),
			String(this.env.HF_MODEL || "").trim(),
			lines,
			lang,
			source,
		);
	}

	async viaGemini(lines, lang, source) {
		const key = String(this.env.GEMINI_KEY || "").trim();
		if (!key) throw new Error("no key");
		if (Date.now() < GEMINI_QUIET_UNTIL) throw new Error("out of quota a moment ago");
		const model = String(this.env.GEMINI_MODEL || "gemini-3.5-flash-lite").trim();
		const question = "source language: " + source + "\ntarget language: " + lang + "\n" + JSON.stringify(lines);
		const answer = await fetch(
			"https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent",
			{
				method: "POST",
				headers: { "x-goog-api-key": key, "Content-Type": "application/json" },
				body: JSON.stringify({
					systemInstruction: { parts: [{ text: TRANSLATE_SYSTEM }] },
					contents: [{ role: "user", parts: [{ text: question }] }],
					generationConfig: { temperature: 0.2, maxOutputTokens: TRANSLATE_MAX_TOKENS },
				}),
				signal: AbortSignal.timeout(SPARE_TIMEOUT),
			},
		);
		if (answer.status === 429) {
			// Its quota is spent for now: asking it again on the next page only costs the page time.
			GEMINI_QUIET_UNTIL = Date.now() + QUIET_MILLIS;
			throw new Error("HTTP 429");
		}
		if (!answer.ok) throw new Error("HTTP " + answer.status);
		const j = await answer.json().catch(() => ({}));
		const text = (j?.candidates?.[0]?.content?.parts || []).map((part) => String(part?.text || "")).join("");
		return { translations: readTranslations(text, lines) };
	}

	// The services that speak OpenAI's chat shape: the page goes in the question and the answer is JSON. One
	// helper, four keys: a provider with no key is passed over, and one whose model is not set is passed over too.
	async viaOpenAi(url, key, model, lines, lang, source) {
		if (!key) throw new Error("no key");
		if (!model) throw new Error("no model");
		const question = "source language: " + source + "\ntarget language: " + lang + "\n" + JSON.stringify(lines);
		const answer = await fetch(url, {
			method: "POST",
			headers: { Authorization: "Bearer " + key, "Content-Type": "application/json" },
			body: JSON.stringify({
				model,
				messages: [{ role: "system", content: TRANSLATE_SYSTEM }, { role: "user", content: question }],
				temperature: 0.2,
				max_tokens: TRANSLATE_MAX_TOKENS,
			}),
			signal: AbortSignal.timeout(TRANSLATE_TIMEOUT),
		});
		if (!answer.ok) throw new Error("HTTP " + answer.status);
		const j = await answer.json().catch(() => ({}));
		const text = String(j?.choices?.[0]?.message?.content || "");
		return { translations: readTranslations(text, lines) };
	}

	async viaGroq(lines, lang, source) {
		return this.viaOpenAi(
			"https://api.groq.com/openai/v1/chat/completions",
			String(this.env.GROQ_KEY || "").trim(),
			String(this.env.GROQ_MODEL || "openai/gpt-oss-120b").trim(),
			lines, lang, source,
		);
	}

	// MyMemory takes one short line per request and needs the source language spelled as a pair. The address in
	// MYMEMORY_EMAIL is what raises its free day from five thousand characters to fifty thousand.
	async viaMyMemory(lines, lang, source) {
		if (!source || source === "unknown") throw new Error("no source language");
		const email = String(this.env.MYMEMORY_EMAIL || "").trim();
		const translations = await Promise.all(
			lines.map(async (l) => {
				const text = String(l?.text ?? "").slice(0, MYMEMORY_LINE_MAX);
				let url =
					"https://api.mymemory.translated.net/get?q=" + encodeURIComponent(text) +
					"&langpair=" + encodeURIComponent(source + "|" + lang);
				if (email) url += "&de=" + encodeURIComponent(email);
				const answer = await fetch(url, { signal: AbortSignal.timeout(TRANSLATE_TIMEOUT) });
				if (!answer.ok) return { id: l.id, t: "" };
				const j = await answer.json().catch(() => ({}));
				const t = String(j?.responseData?.translatedText || "").trim();
				const usable = t && !/QUERY LENGTH LIMIT|MYMEMORY WARNING|NO QUERY SPECIFIED|INVALID/i.test(t) && !foreignScript(t, lang);
				return { id: l.id, t: usable ? t : "" };
			}),
		);
		return { translations };
	}

	// Google's own translate endpoint, the one its web page calls: no key, one line per request, and no promise
	// that it keeps answering. It is last in the chain for that reason.
	async viaGtx(lines, lang, source) {
		const from = source && source !== "unknown" ? source : "auto";
		const translations = await Promise.all(
			lines.map(async (l) => {
				const url =
					"https://translate.googleapis.com/translate_a/single?client=gtx&sl=" + encodeURIComponent(from) +
					"&tl=" + encodeURIComponent(lang) + "&dt=t&q=" + encodeURIComponent(String(l?.text ?? "").slice(0, 1500));
				const answer = await fetch(url, { signal: AbortSignal.timeout(TRANSLATE_TIMEOUT) });
				if (!answer.ok) return { id: l.id, t: "" };
				const j = await answer.json().catch(() => null);
				const parts = Array.isArray(j?.[0]) ? j[0] : [];
				const t = parts.map((part) => String(part?.[0] || "")).join("").trim();
				return { id: l.id, t: t && !foreignScript(t, lang) ? t : "" };
			}),
		);
		return { translations };
	}

	// One round to the model, with the answer as text: the prompt is the system message and the page is the question.
	async askOther(system, question) {
		return this.askModel(TRANSLATE_MODEL_AGAIN, system, question);
	}

	// One of this account's other models, asked the same way as the first one.
	async askModel(model, system, question) {
		const messages = [{ role: "system", content: system }];
		if (question) messages.push({ role: "user", content: question });
		let result;
		try {
			result = await this.env.AI.run(model, {
				messages,
				max_tokens: TRANSLATE_MAX_TOKENS,
				temperature: 0.2,
			});
		} catch (e) {
			throw new HttpError(502, "The model did not answer");
		}
		const said = result?.response ?? result?.choices?.[0]?.message?.content ?? "";
		return typeof said === "string" ? said : JSON.stringify(said ?? "");
	}

	// The whole page, through one of the account's other models.
	async viaCloudflareModel(model, lines, lang, source) {
		const question = "source language: " + source + "\ntarget language: " + lang + "\n" + JSON.stringify(lines);
		const answer = await this.askModel(model, TRANSLATE_SYSTEM, question);
		return { translations: readTranslations(answer, lines) };
	}

	async ask(system, question) {
		const messages = [{ role: "system", content: system }];
		if (question) messages.push({ role: "user", content: question });
		let result;
		try {
			result = await this.env.AI.run(TRANSLATE_MODEL, {
				messages,
				max_tokens: TRANSLATE_MAX_TOKENS,
				temperature: 0.2,
			});
		} catch (e) {
			throw new HttpError(502, "The translation model did not answer");
		}
		const said = result?.response ?? result?.choices?.[0]?.message?.content ?? "";
		// A model that answers with structure, not text, comes back as an object: String() would lose it.
		return typeof said === "string" ? said : JSON.stringify(said ?? "");
	}

	// --- the one-time copy of what this account already had on the accounts server ---

	async ensureMigrated(key, token) {
		if (await this.s.get("mig:" + key)) return;
		const base = String(this.env.ACCOUNTS_URL || "").replace(/\/+$/, "");
		if (!base) return;
		const headers = { Authorization: "Bearer " + token, "X-Koma": "1" };
		let done = true;

		try {
			const r = await fetch(base + "/api/backup/tachibk", { headers });
			if (r.ok) {
				const j = await r.json().catch(() => ({}));
				if (typeof j.data === "string" && j.data.length) {
					// the copy keeps the time the accounts server gave it, so a phone can tell which is newer
					await this.blobPut(key, { data: j.data }, Number(j.updated) || Date.now());
				}
			} else if (r.status !== 404) {
				done = false;
			}
		} catch (e) {
			done = false;
		}

		let cursor = null;
		let pages = 0;
		while (done) {
			const q = base + "/api/history?limit=" + HISTORY_PAGE_MAX + (cursor ? "&cursor=" + encodeURIComponent(cursor) : "");
			let page;
			try {
				const r = await fetch(q, { headers });
				if (!r.ok) {
					done = false;
					break;
				}
				page = await r.json().catch(() => ({}));
			} catch (e) {
				done = false;
				break;
			}
			for (const record of page.records || []) await this.saveHistory(key, record, { keepTimes: true });
			cursor = page.next || null;
			if (!cursor || ++pages >= MIGRATE_PAGES) break;
		}

		// Only a finished pass is remembered: a half copy is taken again on the next call, and a record that is
		// already here is left alone because the same work at the same time is one reading.
		if (done) await this.s.put("mig:" + key, Date.now());
	}

	// --- the saved copy: base64 split into pieces small enough for storage ---

	async blobGet(key) {
		const meta = await this.s.get("b:" + key);
		if (!meta) return json({ data: null, updated: null });
		const keys = Array.from({ length: meta.n }, (_, i) => `b:${key}:${i}`);
		const parts = await this.s.get(keys);
		const data = keys.map((k) => parts.get(k) || "").join("");
		return json({ data, updated: meta.updated });
	}

	async blobPut(key, { data }, updated = Date.now()) {
		if (typeof data !== "string" || data.length === 0) throw new HttpError(400, "Nothing to save");
		if (data.length > MAX_PROGRESS) throw new HttpError(413, "Too large");
		const old = await this.s.get("b:" + key);
		const n = Math.ceil(data.length / CHUNK);
		const entries = {};
		for (let i = 0; i < n; i++) entries[`b:${key}:${i}`] = data.slice(i * CHUNK, (i + 1) * CHUNK);
		entries["b:" + key] = { n, updated };
		const all = Object.entries(entries);
		for (let i = 0; i < all.length; i += 100) await this.s.put(Object.fromEntries(all.slice(i, i + 100)));
		if (old && old.n > n) {
			await this.s.delete(Array.from({ length: old.n - n }, (_, i) => `b:${key}:${n + i}`));
		}
		return json({ ok: true, updated });
	}

	async blobDelete(key) {
		const meta = await this.s.get("b:" + key);
		if (meta) await this.s.delete(["b:" + key, ...Array.from({ length: meta.n }, (_, i) => `b:${key}:${i}`)]);
		return json({ ok: true });
	}

	async listBackups(key) {
		const meta = await this.s.get("b:" + key);
		return json({ slots: [{ name: SLOT, updated: meta?.updated || null, chunks: meta?.n || 0 }] });
	}

	async syncInfo() {
		return json({
			version: 2,
			slots: [SLOT],
			history: { max_records: HISTORY_MAX, page_max: HISTORY_PAGE_MAX, bulk_max: HISTORY_BULK },
			limits: { max_blob_bytes: MAX_PROGRESS, chunk_bytes: CHUNK },
		});
	}

	// --- reading history: one record per work, newest first ---

	async getHistory(key, work) {
		const record = await this.s.get("h:" + key + ":" + work);
		if (!record) throw new HttpError(404, "No history for this work");
		return json({ record });
	}

	async listHistory(key, params) {
		const asked = Math.floor(Number(params.get("limit")) || HISTORY_PAGE);
		const limit = Math.max(1, Math.min(HISTORY_PAGE_MAX, asked));
		const since = Math.floor(Number(params.get("since")) || 0);
		const index = "hx:" + key + ":";
		const opts = { prefix: index, limit };
		// the index runs newest first, so "changed since" is everything before that point
		if (since > 0) opts.end = index + invTime(since - 1) + ":";
		const cursor = String(params.get("cursor") || "");
		if (cursor) {
			// start after the row the last page ended on
			opts.start = index + cursor;
			opts.limit = limit + 1;
		}
		const page = await this.s.list(opts);
		const rows = [...page.entries()];
		if (cursor && rows.length && rows[0][0] === opts.start) rows.shift();
		rows.length = Math.min(rows.length, limit);
		const records = await this.recordsFor(key, rows.map(([, work]) => work));
		const next = rows.length === limit ? rows[rows.length - 1][0].slice(index.length) : null;
		const out = { records, next };
		if (since > 0) out.deleted = await this.tombstones(key, since);
		return json(out);
	}

	async recordsFor(key, works) {
		if (!works.length) return [];
		const found = await this.s.get(works.map((w) => "h:" + key + ":" + w));
		return works.map((w) => found.get("h:" + key + ":" + w)).filter(Boolean);
	}

	async putHistory(key, pathWork, payload) {
		const record = await historyRecord(payload, pathWork);
		return json(await this.saveHistory(key, record));
	}

	async pushHistory(key, payload) {
		const list = Array.isArray(payload) ? payload : Array.isArray(payload?.records) ? payload.records : null;
		if (!list) throw new HttpError(400, "Send {records: [...]}");
		if (list.length > HISTORY_BULK) throw new HttpError(413, "Too many records in one call");
		const saved = [];
		let stale = 0;
		// one at a time: the count of records has to stay right
		for (const item of list) {
			const done = await this.saveHistory(key, await historyRecord(item, null));
			if (done.stale) stale++;
			else saved.push(done.record);
		}
		return json({ saved: saved.length, stale, records: saved });
	}

	async saveHistory(key, record, { keepTimes = false } = {}) {
		const idKey = "h:" + key + ":" + record.work_id;
		const old = await this.s.get(idKey);
		// the newest client timestamp wins: an older push never overwrites a newer read
		if (old && old.updated_at > record.updated_at) return { record: old, stale: true };
		if (old && keepTimes && old.updated_at === record.updated_at) return { record: old, stale: true };
		const now = Date.now();
		const stored = keepTimes
			? { ...record, created_at: record.created_at || old?.created_at || now, server_updated_at: record.server_updated_at || now }
			: { ...record, title: record.title || old?.title || null, created_at: old?.created_at || now, server_updated_at: now };
		if (old) await this.s.delete("hx:" + key + ":" + invTime(old.server_updated_at) + ":" + record.work_id);
		await this.s.put({ [idKey]: stored, ["hx:" + key + ":" + invTime(stored.server_updated_at) + ":" + record.work_id]: record.work_id });
		if (!old) {
			const count = ((await this.s.get("hc:" + key)) || 0) + 1;
			await this.s.put("hc:" + key, count);
			if (count > HISTORY_MAX) await this.trimHistory(key, count - HISTORY_MAX);
		}
		return { record: stored, stale: false };
	}

	async trimHistory(key, over) {
		const index = "hx:" + key + ":";
		const oldest = await this.s.list({ prefix: index, reverse: true, limit: Math.min(over, 200) });
		const keys = [];
		for (const [k, work] of oldest) keys.push(k, "h:" + key + ":" + work);
		if (keys.length) await this.s.delete(keys);
		await this.s.put("hc:" + key, HISTORY_MAX);
	}

	async deleteHistory(key, work) {
		const record = await this.s.get("h:" + key + ":" + work);
		if (record) {
			await this.s.delete(["h:" + key + ":" + work, "hx:" + key + ":" + invTime(record.server_updated_at) + ":" + work]);
			const count = (await this.s.get("hc:" + key)) || 0;
			await this.s.put("hc:" + key, Math.max(0, count - 1));
		}
		// a tombstone tells the other device the record went away
		const now = Date.now();
		await this.s.put("ht:" + key + ":" + invTime(now) + ":" + work, { work_id: work, deleted_at: now });
		await this.pruneTombstones(key);
		return json({ ok: true });
	}

	async clearHistory(key) {
		const index = "hx:" + key + ":";
		let deleted = 0;
		for (;;) {
			const page = await this.s.list({ prefix: index, limit: 100 });
			if (page.size === 0) break;
			const keys = [];
			for (const [k, work] of page) keys.push(k, "h:" + key + ":" + work);
			await this.s.delete(keys);
			deleted += page.size;
			if (deleted >= HISTORY_MAX) break;
		}
		await this.s.delete("hc:" + key);
		return json({ ok: true, deleted });
	}

	async tombstones(key, since) {
		const index = "ht:" + key + ":";
		const page = await this.s.list({ prefix: index, limit: 200, end: index + invTime(since - 1) + ":" });
		return [...page.values()];
	}

	async pruneTombstones(key) {
		const index = "ht:" + key + ":";
		const cutoff = Date.now() - TOMBSTONE_DAYS * DAY;
		const page = await this.s.list({ prefix: index, limit: 100, start: index + invTime(cutoff) });
		if (page.size) await this.s.delete([...page.keys()]);
	}

	// --- deleting an account takes everything it owns here with it ---

	async purge(key) {
		if (!key) throw new HttpError(400, "Send the account id");
		const del = [];
		const all = await this.s.list();
		for (const [k] of all) {
			const p = k.split(":");
			if (p[0] === "b" && p[1] === key) del.push(k);
			else if (p[0] === "h" && p[1] === key) del.push(k);
			else if (p[0] === "hx" && p[1] === key) del.push(k);
			else if (p[0] === "ht" && p[1] === key) del.push(k);
			else if (p[0] === "hc" && p[1] === key) del.push(k);
			else if (p[0] === "mig" && p[1] === key) del.push(k);
		}
		for (let i = 0; i < del.length; i += 100) await this.s.delete(del.slice(i, i + 100));
		return del.length;
	}
}

// --- the shapes, kept the same as the accounts server's so a client needs no second parser ---

// Storage keys are read in ascending order, so time is written backwards: newest first.
function invTime(ts) {
	return String(Math.max(0, 9999999999999 - Math.floor(Number(ts) || 0))).padStart(13, "0");
}

// The id kone uses for a work: sha1 of the lowercased title with everything but letters and digits dropped.
async function historyWorkId(workId, title) {
	const id = String(workId || "").trim();
	if (id) {
		if (!/^w[0-9a-f]{8,40}$/.test(id)) throw new HttpError(400, "Bad work id");
		return id;
	}
	const name = String(title || "").trim();
	if (!name) throw new HttpError(400, "Send a title or a work id");
	const normalized = name.toLowerCase().replace(/[^\p{L}\p{N}]/gu, "") || name;
	const digest = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(normalized));
	const hex = [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
	return "w" + hex.slice(0, 16);
}

// One history record, from whatever the client could send. Everything about the chapter is optional.
async function historyRecord(payload, pathWork) {
	if (!payload || typeof payload !== "object") throw new HttpError(400, "Bad request");
	const title = clip(payload.title ?? payload.manga?.title, 300);
	const chapter = payload.chapter && typeof payload.chapter === "object" ? payload.chapter : {};
	const page = intOrNull(payload.page);
	const pages = intOrNull(payload.pages ?? payload.total_pages);
	let percent = Number(payload.percent);
	percent = Number.isFinite(percent) ? Math.round(Math.min(1, Math.max(0, percent)) * 10000) / 10000 : null;
	if (percent == null && page != null && pages) percent = Math.round((page / pages) * 10000) / 10000;
	const at = Number(payload.updated_at ?? payload.updatedAt);
	const now = Date.now();
	return {
		work_id: await historyWorkId(pathWork || payload.work_id || payload.workId, title),
		title: title || null,
		source: clip(payload.source, 64),
		source_id: clip(payload.source_id ?? payload.sourceId, 512),
		chapter: {
			id: clip(chapter.id ?? payload.chapter_id, 64),
			name: clip(chapter.name ?? payload.chapter_name, 200),
			number: clip(chapter.number ?? payload.chapter_number, 32),
			url: clip(chapter.url ?? payload.chapter_url, 2048),
		},
		page,
		pages,
		percent,
		read: payload.read === undefined ? true : !!payload.read,
		updated_at: Number.isFinite(at) && at > 0 ? Math.min(Math.floor(at), now) : now,
	};
}

// A provider that answers in the order it was asked: one line per answer, and an empty line where it gave none.
function fill(lines, answers, lang) {
	return lines.map((l, i) => {
		const t = String(answers[i] || "").trim();
		return { id: l.id, t: t && !foreignScript(t, lang) ? t : "" };
	});
}

function dayKey(uid) {
	return "tr:" + uid + ":" + new Date().toISOString().slice(0, 10);
}

// A translation into one language that carries another language's characters is a mistranslation, not a translation.
function foreignScript(text, lang) {
	if (/^(ja|ko|zh|zh-CN|zh-TW)$/.test(lang)) return false;
	return /[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uac00-\ud7af\u1100-\u11ff]/.test(text);
}

// The model is asked for JSON and usually gives it, but a stray fence or a word before it must not lose the page.
function readTranslations(answer, lines) {
	const start = answer.indexOf("[");
	const end = answer.lastIndexOf("]");
	let list = [];
	if (start >= 0 && end > start) {
		try {
			list = JSON.parse(answer.slice(start, end + 1));
		} catch (e) {
			list = [];
		}
	}
	const byId = new Map();
	for (const item of Array.isArray(list) ? list : []) {
		const id = Number(item?.id);
		const t = String(item?.t ?? item?.text ?? "").trim();
		if (Number.isFinite(id) && t) byId.set(id, t);
	}
	// A line the model left out comes back empty, and the app keeps that line as it was.
	return lines.map((l) => ({ id: l.id, t: byId.get(l.id) || "" }));
}

function clip(v, max) {
	if (v == null) return null;
	const s = String(v).trim();
	return s ? s.slice(0, max) : null;
}

function intOrNull(v) {
	const n = Number(v);
	if (!Number.isFinite(n) || n < 0) return null;
	return Math.min(1000000, Math.floor(n));
}

class HttpError extends Error {
	constructor(status, message) {
		super(message);
		this.status = status;
	}
}

function json(obj, status = 200) {
	return new Response(JSON.stringify(obj), {
		status,
		headers: { "Content-Type": "application/json; charset=utf-8" },
	});
}

async function body(request) {
	try {
		return await request.json();
	} catch {
		throw new HttpError(400, "Bad request");
	}
}
