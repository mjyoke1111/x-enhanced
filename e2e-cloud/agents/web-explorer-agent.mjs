import { chromium, webkit, firefox, devices } from "playwright";
import AxeBuilder from "@axe-core/playwright";
import { mkdirSync, writeFileSync, appendFileSync, existsSync } from "node:fs";
import { join, resolve } from "node:path";

const BASE_URL = (process.env.BASE_URL ?? "http://127.0.0.1:4173").replace(/\/$/, "");
const RUN_MODE = process.env.RUN_MODE ?? "pr"; // "pr" | "full"
const ENABLE_LLM = (process.env.ENABLE_LLM_EXPLORER ?? "true").toLowerCase() !== "false";
const OUT_DIR = resolve(process.env.OUT_DIR ?? "e2e-cloud/out/web-agent");

const LLM_KEY =
  process.env.QA_LLM_API_KEY ||
  process.env.OPENAI_API_KEY ||
  process.env.OPENROUTER_API_KEY ||
  process.env.GITHUB_TOKEN ||
  "";
const LLM_BASE_URL = (
  process.env.QA_LLM_BASE_URL ||
  (process.env.OPENROUTER_API_KEY && !process.env.QA_LLM_API_KEY && !process.env.OPENAI_API_KEY
    ? "https://openrouter.ai/api/v1"
    : "https://models.github.ai/inference")
).replace(/\/$/, "");
const LLM_MODEL = process.env.QA_LLM_MODEL || "openai/gpt-4o-mini";
const LLM_FALLBACK_MODEL = process.env.QA_LLM_FALLBACK_MODEL || "openai/gpt-4o";

mkdirSync(OUT_DIR, { recursive: true });

const PERSONAS = [
  {
    id: "new-user-phone-light",
    browser: "chromium",
    deviceName: "Pixel 7",
    locale: "en-US",
    colorScheme: "light",
    dir: "ltr",
    fontScalePx: null,
    reducedMotion: "no-preference",
    degradedNetwork: false,
    modes: ["pr", "full"],
    goal:
      "Check whether X Enhanced translates fullscreen photo & video captions, switch the Translation stage to Photo & video captions, find the Translator patch in the patch explorer, and locate the Morphe Manager install link.",
  },
  {
    id: "power-user-desktop-dark",
    browser: "chromium",
    deviceName: "Desktop Chrome",
    viewport: { width: 1440, height: 900 },
    locale: "en-US",
    colorScheme: "dark",
    dir: "ltr",
    fontScalePx: null,
    reducedMotion: "no-preference",
    degradedNetwork: false,
    modes: ["pr", "full"],
    goal:
      "Compare Bing Edge vs Custom LLM behavior on X Articles WebView with Pre-translate hold toggled off, open and close the architecture poster modal, and find the SLSA build provenance verification command.",
  },
  {
    id: "a11y-largetext-keyboard",
    browser: "webkit",
    deviceName: "iPhone SE",
    locale: "en-US",
    colorScheme: "dark",
    dir: "ltr",
    fontScalePx: 32,
    reducedMotion: "reduce",
    degradedNetwork: false,
    modes: ["pr", "full"],
    goal:
      "Test the showcase with 200% root font scaling on a 375px screen, verify zero horizontal overflow, check tablist keyboard navigation, and verify modal focus capture and restoration.",
  },
  {
    id: "rtl-flaky-network",
    browser: "chromium",
    deviceName: "iPhone 13",
    locale: "ar-SA",
    colorScheme: "dark",
    dir: "rtl",
    fontScalePx: null,
    reducedMotion: "no-preference",
    degradedNetwork: true,
    modes: ["pr", "full"],
    goal:
      "Open the site in RTL mode while catalog JSON fetches fail, verify the error/fallback state is intelligible without throwing JS errors or overflowing, then recover and verify back/forward section navigation.",
  },
  {
    id: "firefox-desktop-light",
    browser: "firefox",
    deviceName: "Desktop Firefox",
    viewport: { width: 1280, height: 800 },
    locale: "fr-FR",
    colorScheme: "light",
    dir: "ltr",
    fontScalePx: null,
    reducedMotion: "no-preference",
    degradedNetwork: false,
    modes: ["full"],
    goal:
      "Explore the patch catalog in Firefox with French locale and light OS preference, test search empty state and category filters, and verify release metadata hydration.",
  },
  {
    id: "ipad-tablet-dark",
    browser: "webkit",
    deviceName: "iPad (gen 7)",
    locale: "ja-JP",
    colorScheme: "dark",
    dir: "ltr",
    fontScalePx: null,
    reducedMotion: "no-preference",
    degradedNetwork: false,
    modes: ["full"],
    goal:
      "Verify responsive layout around the 860px tablet breakpoint in WebKit, test Translation surface tabs and patch search, and verify modal and footer links.",
  },
];

function browserLauncher(name) {
  if (name === "webkit") return webkit;
  if (name === "firefox") return firefox;
  return chromium;
}

async function callVisionLlm(messages, model = LLM_MODEL) {
  if (!ENABLE_LLM) {
    return { status: "disabled", error: "ENABLE_LLM_EXPLORER=false", data: null };
  }
  if (!LLM_KEY) {
    return { status: "no_key", error: "No LLM API key or GITHUB_TOKEN set", data: null };
  }

  const endpoint = `${LLM_BASE_URL}/chat/completions`;
  const headers = {
    "Content-Type": "application/json",
    Accept: "application/json",
    Authorization: `Bearer ${LLM_KEY}`,
    "User-Agent": "x-enhanced-e2e-cloud/1.0",
  };

  try {
    const res = await fetch(endpoint, {
      method: "POST",
      headers,
      body: JSON.stringify({
        model,
        messages,
        max_tokens: 550,
        temperature: 0.1,
        response_format: { type: "json_object" },
      }),
      signal: AbortSignal.timeout(35_000),
    });
    const text = await res.text();
    if (!res.ok) {
      return {
        status: `http_${res.status}`,
        error: `HTTP ${res.status} from ${endpoint} (${model}): ${text.slice(0, 300)}`,
        data: null,
      };
    }
    let parsed;
    try {
      parsed = JSON.parse(text);
    } catch {
      return {
        status: "non_json_response",
        error: `Non-JSON body from ${endpoint}: ${text.slice(0, 200)}`,
        data: null,
      };
    }
    const content = parsed?.choices?.[0]?.message?.content;
    if (!content) {
      return {
        status: "empty_completion",
        error: `Empty completion from ${model}`,
        data: null,
      };
    }
    const cleaned = content.replace(/^```json\s*/i, "").replace(/```\s*$/i, "").trim();
    return { status: "ok", error: null, data: JSON.parse(cleaned), model };
  } catch (err) {
    return {
      status: "error",
      error: `LLM request error (${model}): ${err?.message || String(err)}`,
      data: null,
    };
  }
}

async function captureDomSnapshot(page) {
  return await page.evaluate(() => {
    const interactiveSelector = [
      "a[href]",
      "button",
      "input",
      "select",
      "textarea",
      "[role='tab']",
      "[role='button']",
      "label",
    ].join(",");

    const elements = [];
    const seen = new Set();
    let idx = 1;
    for (const el of document.querySelectorAll(interactiveSelector)) {
      if (seen.has(el)) continue;
      seen.add(el);
      const rect = el.getBoundingClientRect();
      const style = window.getComputedStyle(el);
      const visible =
        rect.width > 0 &&
        rect.height > 0 &&
        style.display !== "none" &&
        style.visibility !== "hidden";
      if (!visible) continue;

      const ref = `e${idx++}`;
      el.setAttribute("data-qa-ref", ref);
      elements.push({
        ref,
        tag: el.tagName.toLowerCase(),
        id: el.id || null,
        role: el.getAttribute("role") || null,
        type: el.getAttribute("type") || null,
        text: (el.textContent || "").replace(/\s+/g, " ").trim().slice(0, 90),
        ariaLabel: el.getAttribute("aria-label") || null,
        ariaSelected: el.getAttribute("aria-selected") || null,
        ariaExpanded: el.getAttribute("aria-expanded") || null,
        href: el.getAttribute("href") || null,
        placeholder: el.getAttribute("placeholder") || null,
        rect: {
          x: Math.round(rect.x),
          y: Math.round(rect.y),
          w: Math.round(rect.width),
          h: Math.round(rect.height),
        },
      });
      if (elements.length >= 65) break;
    }

    const imgs = Array.from(document.querySelectorAll("img"));
    const brokenImages = imgs
      .filter((i) => i.complete && i.naturalWidth === 0)
      .map((i) => i.getAttribute("src"));

    return {
      url: location.href,
      title: document.title,
      theme: document.documentElement.getAttribute("data-theme"),
      dir: document.documentElement.dir || "ltr",
      scrollWidth: document.documentElement.scrollWidth,
      innerWidth: window.innerWidth,
      horizontalOverflow: document.documentElement.scrollWidth > window.innerWidth + 1,
      scrollY: Math.round(window.scrollY),
      patchCountText: document.getElementById("patch-count")?.textContent?.trim() || "",
      pipeExecText: document.getElementById("pipe-exec")?.textContent?.trim() || "",
      pipeBatchText: document.getElementById("pipe-batch")?.textContent?.trim() || "",
      modalHidden: document.getElementById("poster-modal")?.getAttribute("aria-hidden") || "",
      brokenImages,
      elements,
    };
  });
}

async function runUxAndA11yChecks(page, persona, logFn) {
  const checks = [];
  const findings = [];

  // 1. Axe-core WCAG 2.0 / 2.1 A+AA check
  let axeSummary = { violations: [], passesCount: 0, error: null };
  try {
    const results = await new AxeBuilder({ page })
      .withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"])
      .analyze();
    axeSummary = {
      passesCount: results.passes.length,
      violations: results.violations.map((v) => ({
        id: v.id,
        impact: v.impact,
        help: v.help,
        helpUrl: v.helpUrl,
        nodesCount: v.nodes.length,
        targets: v.nodes.slice(0, 3).map((n) => n.target.join(" ")),
      })),
      error: null,
    };
    for (const v of axeSummary.violations) {
      if (v.impact === "critical" || v.impact === "serious") {
        findings.push({
          source: "axe-core",
          severity: "high",
          category: "accessibility",
          title: `WCAG ${v.impact} violation: ${v.id} (${v.nodesCount} node(s))`,
          details: `${v.help} — targets: ${v.targets.join(", ")}`,
        });
      } else {
        findings.push({
          source: "axe-core",
          severity: "medium",
          category: "accessibility",
          title: `WCAG ${v.impact || "moderate"} violation: ${v.id} (${v.nodesCount} node(s))`,
          details: `${v.help} — targets: ${v.targets.join(", ")}`,
        });
      }
    }
    checks.push({ name: "axe_wcag_audit", ok: true, detail: `${axeSummary.violations.length} violations` });
  } catch (err) {
    axeSummary.error = err?.message || String(err);
    checks.push({ name: "axe_wcag_audit", ok: false, detail: axeSummary.error });
  }

  // 2. Horizontal overflow check
  const overflowInfo = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
  }));
  const hasOverflow = overflowInfo.scrollWidth > overflowInfo.innerWidth + 1;
  checks.push({
    name: "no_horizontal_overflow",
    ok: !hasOverflow,
    detail: `scrollWidth=${overflowInfo.scrollWidth}, innerWidth=${overflowInfo.innerWidth}`,
  });
  if (hasOverflow) {
    findings.push({
      source: "experience-probe",
      severity: "high",
      category: "layout",
      title: "Horizontal layout overflow",
      details: `scrollWidth (${overflowInfo.scrollWidth}px) exceeds viewport (${overflowInfo.innerWidth}px) on ${persona.deviceName} (fontScalePx=${persona.fontScalePx || "default"}, dir=${persona.dir})`,
    });
  }

  // 3. Touch target minimum size (WCAG 2.2 AA >= 24x24) on mobile/tablet
  const isTouchDevice = Boolean(persona.deviceName && !persona.deviceName.startsWith("Desktop"));
  if (isTouchDevice) {
    const undersized = await page.evaluate(() => {
      const els = document.querySelectorAll("a[href], button, input[type='checkbox']");
      const bad = [];
      for (const el of els) {
        const style = window.getComputedStyle(el);
        const r = el.getBoundingClientRect();
        if (r.width === 0 || r.height === 0 || style.display === "none" || style.visibility === "hidden") continue;
        if (el.classList.contains("skip-link")) continue;
        if (r.width < 24 || r.height < 24) {
          bad.push({
            id: el.id || null,
            tag: el.tagName.toLowerCase(),
            text: (el.textContent || "").trim().slice(0, 40),
            w: Math.round(r.width),
            h: Math.round(r.height),
          });
        }
      }
      return bad;
    });
    checks.push({
      name: "mobile_touch_target_size_24px",
      ok: undersized.length === 0,
      detail: undersized.length ? JSON.stringify(undersized.slice(0, 5)) : "all >= 24x24px",
    });
    if (undersized.length > 0) {
      findings.push({
        source: "experience-probe",
        severity: "medium",
        category: "accessibility",
        title: `Small touch targets (<24x24px) on ${persona.deviceName}`,
        details: `${undersized.length} interactive control(s) smaller than 24x24px: ${JSON.stringify(undersized.slice(0, 4))}`,
      });
    }
  }

  // 4. Light-theme OS respect & theme toggle persistence across reload
  if (persona.colorScheme === "light") {
    const initialTheme = await page.getAttribute("html", "data-theme");
    if (initialTheme !== "light") {
      findings.push({
        source: "experience-probe",
        severity: "medium",
        category: "theming",
        title: "OS light color-scheme preference ignored on initial load",
        details: `Browser prefers-color-scheme=light, but <html data-theme="${initialTheme}"> hardcoded dark on first load.`,
      });
    }
    try {
      if (initialTheme !== "light") {
        await page.locator("#theme-toggle").click();
      }
      const toggledTheme = await page.getAttribute("html", "data-theme");
      await page.reload({ waitUntil: "domcontentloaded" });
      if (persona.dir === "rtl") {
        await page.evaluate(() => { document.documentElement.dir = "rtl"; });
      }
      const afterReloadTheme = await page.getAttribute("html", "data-theme");
      const persisted = toggledTheme === "light" && afterReloadTheme === "light";
      checks.push({
        name: "theme_toggle_persists_across_reload",
        ok: persisted,
        detail: `beforeReload=${toggledTheme}, afterReload=${afterReloadTheme}`,
      });
      if (!persisted) {
        findings.push({
          source: "experience-probe",
          severity: "medium",
          category: "theming",
          title: "Theme toggle resets on page reload",
          details: `User toggled theme to "${toggledTheme}", reloaded, and site reverted to "${afterReloadTheme}" (no localStorage or prefers-color-scheme persistence).`,
        });
      }
    } catch (err) {
      logFn({ event: "theme_probe_error", error: String(err) });
    }
  }

  // 5. Keyboard tablist ArrowRight navigation + modal focus capture/restore (on desktop & a11y personas)
  if (persona.id === "a11y-largetext-keyboard" || persona.id === "power-user-desktop-dark") {
    try {
      const firstTab = page.locator('[role="tablist"] [role="tab"]').first();
      const secondTab = page.locator('[role="tablist"] [role="tab"]').nth(1);
      await firstTab.focus();
      await page.keyboard.press("ArrowRight");
      const secondFocused = await secondTab.evaluate((el) => el === document.activeElement);
      checks.push({
        name: "aria_tablist_arrow_navigation",
        ok: secondFocused,
        detail: secondFocused ? "ArrowRight moved focus to second tab" : "ArrowRight did not move focus across role=tablist",
      });
      if (!secondFocused) {
        findings.push({
          source: "experience-probe",
          severity: "medium",
          category: "accessibility",
          title: "WAI-ARIA tablist ignores ArrowRight/ArrowLeft keyboard navigation",
          details: `Tabs use role="tablist"/role="tab" in docs/site/index.html, so screen-reader and keyboard users expect ArrowRight to move between tabs, but focus stayed on the first tab.`,
        });
      }

      const trigger = page.locator("#poster-trigger");
      await trigger.focus();
      await page.keyboard.press("Enter");
      await page.waitForTimeout(150);
      const modalOpen = (await page.locator("#poster-modal").getAttribute("aria-hidden")) === "false";
      const focusInsideModal = await page.evaluate(() => {
        const modal = document.getElementById("poster-modal");
        return Boolean(modal && document.activeElement && modal.contains(document.activeElement));
      });
      await page.keyboard.press("Escape");
      await page.waitForTimeout(150);
      const modalClosed = (await page.locator("#poster-modal").getAttribute("aria-hidden")) === "true";
      const focusRestored = await trigger.evaluate((el) => el === document.activeElement);

      checks.push({
        name: "modal_focus_management",
        ok: modalOpen && focusInsideModal && modalClosed && focusRestored,
        detail: `open=${modalOpen}, focusInside=${focusInsideModal}, closedOnEsc=${modalClosed}, focusRestored=${focusRestored}`,
      });
      if (modalOpen && !focusInsideModal) {
        findings.push({
          source: "experience-probe",
          severity: "high",
          category: "accessibility",
          title: "Architecture poster dialog opens without moving focus into the modal",
          details: `#poster-modal (role="dialog", aria-modal="true") leaves document.activeElement behind the backdrop on #poster-trigger when opened via keyboard.`,
        });
      }
    } catch (err) {
      logFn({ event: "keyboard_probe_error", error: String(err) });
    }
  }

  // 6. Back/forward hash navigation probe (on RTL / recovery persona)
  if (persona.degradedNetwork) {
    try {
      await page.goto(`${BASE_URL}/#patches`, { waitUntil: "domcontentloaded" });
      await page.goto(`${BASE_URL}/#install`, { waitUntil: "domcontentloaded" });
      await page.goBack({ waitUntil: "domcontentloaded" });
      const backUrl = page.url();
      await page.goForward({ waitUntil: "domcontentloaded" });
      const fwdUrl = page.url();
      const navOk = backUrl.endsWith("#patches") && fwdUrl.endsWith("#install");
      checks.push({
        name: "back_forward_hash_navigation",
        ok: navOk,
        detail: `back=${backUrl}, forward=${fwdUrl}`,
      });
      if (!navOk) {
        findings.push({
          source: "experience-probe",
          severity: "high",
          category: "navigation",
          title: "Browser back/forward navigation failed between showcase sections",
          details: `Expected #patches -> #install roundtrip, got back=${backUrl}, forward=${fwdUrl}`,
        });
      }
    } catch (err) {
      logFn({ event: "back_forward_probe_error", error: String(err) });
    }
  }

  return { checks, findings, axeSummary };
}

async function runFallbackPersonaJourney(page, persona, pDir, log) {
  const steps = [];
  if (persona.id === "new-user-phone-light") {
    steps.push(
      { label: "click_video_tab", run: () => page.getByRole("tab", { name: "Photo & video captions" }).click() },
      { label: "search_translator", run: () => page.locator("#patch-search").fill("Translator") },
      { label: "scroll_install", run: () => page.locator("#install").scrollIntoViewIfNeeded() },
    );
  } else if (persona.id === "power-user-desktop-dark") {
    steps.push(
      { label: "click_article_tab", run: () => page.getByRole("tab", { name: "X Articles WebView" }).click() },
      { label: "click_bing_provider", run: () => page.getByRole("tab", { name: "Bing Edge" }).click() },
      { label: "toggle_hold", run: () => page.locator("#hold-toggle").click() },
      { label: "open_and_close_poster", run: async () => { await page.locator("#poster-trigger").click(); await page.waitForTimeout(200); await page.locator("#modal-close").click(); } },
    );
  } else if (persona.id === "a11y-largetext-keyboard") {
    steps.push(
      { label: "open_mobile_drawer", run: () => page.locator("#nav-toggle").click() },
      { label: "navigate_patches_drawer", run: () => page.locator("#mobile-drawer a[href='#patches']").click() },
      { label: "search_empty_state", run: () => page.locator("#patch-search").fill("nonexistent-xyz") },
      { label: "clear_search", run: () => page.locator("#patch-search").fill("") },
    );
  } else if (persona.id === "rtl-flaky-network") {
    steps.push(
      { label: "inspect_offline_fallback", run: () => page.locator("#patch-count").scrollIntoViewIfNeeded() },
      { label: "restore_network_reload", run: async () => {
        await page.unroute("**/patches-list.json");
        await page.unroute("**/patches-bundle.json");
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.evaluate(() => { document.documentElement.dir = "rtl"; });
        await page.waitForTimeout(700);
      }},
    );
  } else {
    steps.push(
      { label: "click_detail_tab", run: () => page.getByRole("tab", { name: "Post detail" }).click() },
      { label: "filter_translation", run: () => page.locator("[data-cat='translation'], [data-app='x']").first().click() },
      { label: "scroll_verification", run: () => page.locator("#verification, #benchmarks").first().scrollIntoViewIfNeeded() },
    );
  }

  let stepNum = 2;
  for (const s of steps) {
    try {
      await s.run();
      await page.waitForTimeout(300);
      await page.screenshot({ path: join(pDir, `step-${stepNum++}.jpg`), type: "jpeg", quality: 65 });
      log({ event: "fallback_journey_step", step: s.label, ok: true });
    } catch (err) {
      log({ event: "fallback_journey_step", step: s.label, ok: false, error: err?.message || String(err) });
    }
  }
}

async function runPersona(persona) {
  const pDir = join(OUT_DIR, persona.id);
  const videoDir = join(pDir, "video");
  mkdirSync(pDir, { recursive: true });
  mkdirSync(videoDir, { recursive: true });

  const actionLogPath = join(pDir, "action-log.jsonl");
  writeFileSync(actionLogPath, "");
  const log = (entry) => appendFileSync(actionLogPath, JSON.stringify({ ts: new Date().toISOString(), ...entry }) + "\n");

  const launcher = browserLauncher(persona.browser);
  const browser = await launcher.launch({ headless: true });

  const descriptor = devices[persona.deviceName] ? { ...devices[persona.deviceName] } : {};
  delete descriptor.defaultBrowserType;
  const context = await browser.newContext({
    ...descriptor,
    ...(persona.viewport ? { viewport: persona.viewport } : {}),
    locale: persona.locale,
    colorScheme: persona.colorScheme,
    reducedMotion: persona.reducedMotion,
    recordVideo: { dir: videoDir },
  });

  const page = await context.newPage();
  const pageErrors = [];
  const consoleErrors = [];
  const failedRequests = [];

  page.on("pageerror", (err) => pageErrors.push(String(err)));
  page.on("console", (msg) => {
    if (msg.type() === "error") consoleErrors.push(msg.text());
  });
  page.on("requestfailed", (req) => {
    failedRequests.push({ url: req.url(), reason: req.failure()?.errorText || "failed" });
  });

  let abortedCatalogRoutes = false;
  if (persona.degradedNetwork) {
    abortedCatalogRoutes = true;
    await page.route("**/patches-list.json", (route) => route.abort("failed"));
    await page.route("**/patches-bundle.json", (route) => route.abort("failed"));
  }

  const findings = [];
  const history = [];
  let llmStatus = ENABLE_LLM ? "not_called" : "disabled";
  let llmModelUsed = null;
  let goalCompleted = false;
  let confusionReason = null;

  try {
    await page.goto(BASE_URL, { waitUntil: "domcontentloaded", timeout: 30_000 });
    await page.waitForTimeout(800);

    if (persona.dir === "rtl") {
      await page.evaluate(() => {
        document.documentElement.dir = "rtl";
        document.documentElement.lang = "ar";
      });
    }
    if (persona.fontScalePx) {
      await page.evaluate((px) => {
        document.documentElement.style.fontSize = `${px}px`;
      }, persona.fontScalePx);
      await page.waitForTimeout(150);
    }

    const maxTurns = 6;
    let activeModel = LLM_MODEL;

    for (let turn = 1; turn <= maxTurns; turn++) {
      const snap = await captureDomSnapshot(page);
      const shotPath = join(pDir, `step-${turn}.jpg`);
      const shotBuf = await page.screenshot({ path: shotPath, type: "jpeg", quality: 65 });
      const b64 = shotBuf.toString("base64");

      const messages = [
        {
          role: "system",
          content:
            "You are an autonomous human QA tester evaluating a live web page. Inspect the screenshot, DOM elements, and telemetry. Return ONLY valid JSON: {\"thought\": string, \"action\": \"click\"|\"fill\"|\"press\"|\"scroll\"|\"go_back\"|\"finish\", \"ref\": string|null, \"value\": string|null, \"goal_completed\": boolean, \"confusion_reason\": string|null, \"findings\": [{\"severity\": \"high\"|\"medium\"|\"low\", \"category\": string, \"title\": string, \"details\": string}]}. Only report real defects you directly observe.",
        },
        {
          role: "user",
          content: [
            {
              type: "text",
              text: JSON.stringify({
                persona: persona.id,
                device: persona.deviceName,
                locale: persona.locale,
                colorScheme: persona.colorScheme,
                dir: persona.dir,
                fontScalePx: persona.fontScalePx,
                degradedNetworkActive: abortedCatalogRoutes,
                goal: persona.goal,
                turn,
                maxTurns,
                previousActions: history,
                telemetry: {
                  url: snap.url,
                  theme: snap.theme,
                  horizontalOverflow: snap.horizontalOverflow,
                  scrollWidth: snap.scrollWidth,
                  innerWidth: snap.innerWidth,
                  patchCountText: snap.patchCountText,
                  pipeExecText: snap.pipeExecText,
                  pipeBatchText: snap.pipeBatchText,
                  modalHidden: snap.modalHidden,
                  brokenImages: snap.brokenImages,
                  pageErrors,
                },
                interactiveElements: snap.elements,
              }),
            },
            {
              type: "image_url",
              image_url: { url: `data:image/jpeg;base64,${b64}` },
            },
          ],
        },
      ];

      let resp = await callVisionLlm(messages, activeModel);
      if (resp.status !== "ok" && activeModel !== LLM_FALLBACK_MODEL && resp.status.startsWith("http_4")) {
        resp = await callVisionLlm(messages, LLM_FALLBACK_MODEL);
        if (resp.status === "ok") activeModel = LLM_FALLBACK_MODEL;
      }

      if (resp.status !== "ok" || !resp.data) {
        llmStatus = resp.status;
        log({ turn, event: "llm_unavailable", status: resp.status, error: resp.error });
        await runFallbackPersonaJourney(page, persona, pDir, log);
        if (persona.degradedNetwork) abortedCatalogRoutes = false;
        break;
      }

      llmStatus = "ok";
      llmModelUsed = resp.model || activeModel;
      const decision = resp.data;
      log({ turn, model: llmModelUsed, decision });
      history.push({ turn, action: decision.action, ref: decision.ref || null, value: decision.value || null });

      if (Array.isArray(decision.findings)) {
        for (const f of decision.findings) {
          if (f && f.title) {
            findings.push({
              source: "llm-explorer",
              severity: ["high", "medium", "low"].includes(f.severity) ? f.severity : "medium",
              category: f.category || "ux",
              title: String(f.title),
              details: String(f.details || ""),
            });
          }
        }
      }

      if (decision.action === "finish") {
        goalCompleted = Boolean(decision.goal_completed);
        confusionReason = decision.confusion_reason || null;
        break;
      }

      try {
        if (decision.action === "click" && decision.ref) {
          await page.locator(`[data-qa-ref="${decision.ref}"]`).first().click({ timeout: 5000 });
        } else if (decision.action === "fill" && decision.ref) {
          await page.locator(`[data-qa-ref="${decision.ref}"]`).first().fill(String(decision.value ?? ""), { timeout: 5000 });
        } else if (decision.action === "press") {
          await page.keyboard.press(String(decision.value || "Escape"));
        } else if (decision.action === "scroll") {
          const dy = Number(decision.value) || 600;
          await page.mouse.wheel(0, dy);
        } else if (decision.action === "go_back") {
          await page.goBack({ timeout: 5000 });
        }
      } catch (actErr) {
        log({ turn, event: "action_error", error: actErr?.message || String(actErr) });
        history.push({ turn, actionError: actErr?.message || String(actErr) });
      }

      if (persona.degradedNetwork && abortedCatalogRoutes && turn >= 2) {
        await page.unroute("**/patches-list.json");
        await page.unroute("**/patches-bundle.json");
        abortedCatalogRoutes = false;
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.evaluate(() => { document.documentElement.dir = "rtl"; });
      }

      await page.waitForTimeout(350);
    }

    // Always run deterministic UX + WCAG 2.1 AA audit checks
    const audit = await runUxAndA11yChecks(page, persona, log);
    findings.push(...audit.findings);
    writeFileSync(join(pDir, "axe-report.json"), JSON.stringify(audit.axeSummary, null, 2));

    // Final screenshot
    await page.screenshot({ path: join(pDir, "final.png"), fullPage: false });

    const nonFontConsoleErrors = consoleErrors.filter(
      (msg) =>
        !msg.includes("fonts.googleapis.com") &&
        !msg.includes("fonts.gstatic.com") &&
        !(persona.degradedNetwork && msg.includes("ERR_FAILED"))
    );
    if (pageErrors.length > 0 || nonFontConsoleErrors.length > 0) {
      findings.push({
        source: "runtime-telemetry",
        severity: "high",
        category: "runtime-error",
        title: "Uncaught runtime JS or console errors",
        details: JSON.stringify({ pageErrors, consoleErrors: nonFontConsoleErrors }),
      });
    }

    // If LLM was disabled or unavailable, mark deterministic probe completion clearly without faking LLM goal status
    const deterministicOk = audit.checks.every((c) => c.ok) && pageErrors.length === 0;
    if (llmStatus !== "ok") {
      goalCompleted = false;
      confusionReason = `LLM explorer unavailable (${llmStatus}); deterministic UX & axe-core probes ran (ok=${deterministicOk})`;
    }

    return {
      persona: persona.id,
      browser: persona.browser,
      device: persona.deviceName,
      locale: persona.locale,
      colorScheme: persona.colorScheme,
      dir: persona.dir,
      fontScalePx: persona.fontScalePx,
      degradedNetwork: persona.degradedNetwork,
      llmStatus,
      llmModelUsed,
      goalCompleted,
      confusionReason,
      turnsExecuted: history.length,
      checks: audit.checks,
      axeViolationsCount: audit.axeSummary.violations.length,
      findings,
      pageErrors,
      consoleErrors: nonFontConsoleErrors,
      artifactDir: pDir,
    };
  } finally {
    await context.close();
    await browser.close();
  }
}

async function main() {
  const activePersonas = PERSONAS.filter((p) => p.modes.includes(RUN_MODE === "full" ? "full" : "pr"));
  console.log(`Running web-explorer-agent (${RUN_MODE}) against ${BASE_URL} across ${activePersonas.length} personas (LLM_BASE_URL=${LLM_BASE_URL}, LLM_MODEL=${LLM_MODEL})`);

  const results = [];
  for (const persona of activePersonas) {
    console.log(`-> Persona ${persona.id} (${persona.browser} / ${persona.deviceName})`);
    const res = await runPersona(persona);
    results.push(res);
    console.log(
      `   llm=${res.llmStatus} goalCompleted=${res.goalCompleted} axeViolations=${res.axeViolationsCount} findings=${res.findings.length}`
    );
  }

  const outSummary = {
    generatedAt: new Date().toISOString(),
    baseUrl: BASE_URL,
    runMode: RUN_MODE,
    llmBaseUrl: LLM_BASE_URL,
    llmModel: LLM_MODEL,
    personas: results,
  };

  writeFileSync(join(OUT_DIR, "results.json"), JSON.stringify(outSummary, null, 2));
  console.log(`Wrote ${join(OUT_DIR, "results.json")}`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
