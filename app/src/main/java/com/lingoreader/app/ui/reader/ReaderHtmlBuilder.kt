package com.lingoreader.app.ui.reader

import com.google.gson.Gson
import com.lingoreader.app.data.model.AppSettings

object ReaderHtmlBuilder {

    private val gson = Gson()

    /**
     * Builds a silky 60/120fps horizontal paginated novel-style reading document
     * supporting 5 page-turn modes (cover, simulation, slide, fade, none)
     * and double-tap word lookup + single-tap page-turn/menu zones.
     */
    fun buildDocument(
        chapterBodyHtml: String,
        settings: AppSettings,
        dueWords: Set<String>,
        learningWords: Set<String>,
        initialPageRatio: Float,
        duePhrases: List<String> = emptyList(),
        learningPhrases: List<String> = emptyList(),
        bookLanguage: String = "en",
        doubleTapMode: String = if (!settings.vocabModuleEnabled) "read" else if (settings.tapToTranslate) "lookup" else "none"
    ): String {
        val theme = settings.readerTheme
        val dueJson = gson.toJson(dueWords.take(4000))
        val learningJson = gson.toJson(learningWords.take(4000))
        val duePhrasesJson = gson.toJson(duePhrases.take(500))
        val learningPhrasesJson = gson.toJson(learningPhrases.take(500))
        val effectiveDoubleTapMode = when (doubleTapMode) {
            "read", "lookup", "none" -> doubleTapMode
            else -> "none"
        }
        val tapEnabled = effectiveDoubleTapMode != "none"
        val highlightEnabled = settings.highlightVocab
        val turnMode = settings.pageTurnMode.id
        val safeLang = bookLanguage.lowercase().replace(Regex("[^a-z\\-]"), "").ifBlank { "en" }

        return """
<!DOCTYPE html>
<html lang="$safeLang">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
<style>
  :root {
    --bg: ${theme.bgHex};
    --fg: ${theme.textHex};
    --muted: ${theme.secondaryHex};
    --accent: ${theme.accentHex};
    --quote-bg: ${theme.quoteBgHex};
    --font-size: ${settings.fontSizeSp}px;
    --line-height: ${settings.lineHeight};
    --font-family: ${settings.fontFamily.cssFamily};
    --h-margin: ${settings.horizontalMarginDp}px;
  }
  * {
    box-sizing: border-box;
    -webkit-tap-highlight-color: transparent;
  }
  html, body {
    margin: 0;
    padding: 0;
    width: 100%;
    height: 100%;
    overflow: hidden !important;
    overscroll-behavior: none;
    background-color: var(--bg);
    color: var(--fg);
    font-family: var(--font-family);
    font-size: var(--font-size);
    line-height: var(--line-height);
    -webkit-font-smoothing: antialiased;
    touch-action: manipulation;
  }
  #lingo-viewport {
    position: fixed;
    inset: 0;
    overflow: hidden !important;
    background-color: var(--bg);
  }
  .lingo-page-clip {
    position: fixed;
    inset: 0;
    overflow: hidden !important;
    background-color: var(--bg);
    will-change: transform, opacity;
    backface-visibility: hidden;
    -webkit-backface-visibility: hidden;
  }
  #lingo-under-clip {
    z-index: 1;
    visibility: hidden;
    pointer-events: none;
    user-select: none;
    -webkit-user-select: none;
  }
  #lingo-under-dim {
    position: fixed;
    inset: 0;
    z-index: 2;
    background-color: #000;
    opacity: 0;
    pointer-events: none;
    display: none;
  }
  #lingo-top-clip {
    z-index: 3;
  }
  #lingo-edge-shadow {
    position: fixed;
    top: 0;
    bottom: 0;
    left: 0;
    width: 34px;
    z-index: 4;
    pointer-events: none;
    display: none;
    background: linear-gradient(to right, rgba(0,0,0,0.24) 0%, rgba(0,0,0,0.10) 38%, rgba(0,0,0,0) 100%);
    will-change: transform, opacity;
  }
  #lingo-curl-back {
    position: fixed;
    top: 0;
    bottom: 0;
    left: 0;
    width: 48px;
    z-index: 5;
    pointer-events: none;
    display: none;
    background: linear-gradient(
      to right,
      rgba(0,0,0,0.12) 0%,
      var(--quote-bg) 18%,
      var(--bg) 56%,
      rgba(0,0,0,0.16) 94%,
      rgba(0,0,0,0.28) 100%
    );
    box-shadow: -8px 0 18px rgba(0,0,0,0.16), 12px 0 26px rgba(0,0,0,0.22);
    will-change: transform, width, opacity;
  }
  .lingo-content-layer {
    position: absolute;
    top: 22px;
    left: 0;
    width: 100vw;
    height: calc(100vh - 58px);
    padding: 0 var(--h-margin);
    column-width: calc(100vw - 2 * var(--h-margin));
    column-gap: calc(2 * var(--h-margin));
    column-fill: auto;
    word-wrap: break-word;
    overflow-wrap: break-word;
    will-change: transform;
    backface-visibility: hidden;
    -webkit-backface-visibility: hidden;
  }
  .lingo-content-layer > * {
    max-width: 100%;
  }
  h1, h2, h3, h4, h5, h6 {
    line-height: 1.35;
    margin: 0.45em 0 0.65em 0;
    color: var(--fg);
    font-weight: 700;
    break-after: avoid;
    page-break-after: avoid;
  }
  h1 { font-size: 1.42em; }
  h2 { font-size: 1.24em; }
  h3 { font-size: 1.1em; }
  p {
    margin: 0 0 0.85em 0;
    text-align: left;
    orphans: 2;
    widows: 2;
  }
  blockquote {
    margin: 0.8em 0;
    padding: 0.65em 0.95em;
    border-left: 3.5px solid var(--accent);
    background-color: var(--quote-bg);
    border-radius: 0 8px 8px 0;
    color: var(--fg);
    break-inside: avoid;
  }
  blockquote p:last-child {
    margin-bottom: 0;
  }
  code {
    font-family: 'JetBrains Mono', 'Roboto Mono', monospace;
    font-size: 0.85em;
    background-color: var(--quote-bg);
    padding: 1px 5px;
    border-radius: 4px;
    word-break: break-word;
  }
  pre {
    background-color: var(--quote-bg);
    padding: 10px 12px;
    border-radius: 10px;
    line-height: 1.45;
    margin: 0.8em 0;
    white-space: pre-wrap;
    word-break: break-word;
    overflow: hidden;
    break-inside: avoid;
  }
  pre code {
    background: transparent;
    padding: 0;
  }
  ul, ol {
    padding-left: 1.35em;
    margin: 0.5em 0 0.85em 0;
  }
  li {
    margin-bottom: 0.38em;
  }
  hr {
    border: none;
    border-top: 1px solid var(--muted);
    opacity: 0.3;
    margin: 1.2em 0;
  }
  img {
    max-width: 100% !important;
    max-height: calc(100vh - 110px) !important;
    width: auto !important;
    height: auto !important;
    object-fit: contain;
    display: block;
    margin: 0.8em auto;
    border-radius: 8px;
    break-inside: avoid;
  }
  a {
    color: var(--accent);
    text-decoration: underline;
    text-underline-offset: 3px;
  }
  .table-wrap {
    max-width: 100%;
    overflow: hidden;
    margin: 0.8em 0;
    break-inside: avoid;
  }
  table {
    width: 100%;
    border-collapse: collapse;
    font-size: 0.86em;
    table-layout: fixed;
    word-break: break-word;
  }
  th, td {
    border: 1px solid rgba(128,128,128,0.28);
    padding: 6px 8px;
    text-align: left;
  }
  th {
    background-color: var(--quote-bg);
  }
  ruby rt {
    font-size: 0.56em;
    color: var(--muted);
    user-select: none;
    -webkit-user-select: none;
  }
  .lingo-vocab {
    text-decoration-line: underline;
    text-decoration-style: dotted;
    text-decoration-color: #6A8C7E;
    text-decoration-thickness: 1.8px;
    text-underline-offset: 3px;
  }
  .lingo-vocab-due {
    text-decoration-line: underline;
    text-decoration-style: solid;
    text-decoration-color: #D9822B;
    text-decoration-thickness: 2px;
    text-underline-offset: 3px;
  }
  .lingo-tap-active {
    background-color: rgba(217, 130, 43, 0.26);
    text-decoration-line: underline;
    text-decoration-style: solid;
    text-decoration-color: #D9822B;
    text-decoration-thickness: 2.2px;
    text-underline-offset: 3px;
    border-radius: 2px;
  }
  .lingo-tts-active {
    background-color: rgba(217, 130, 43, 0.23);
    border-radius: 3px;
    box-decoration-break: clone;
    -webkit-box-decoration-break: clone;
  }
  #__lingo_end_sentinel {
    display: block;
    width: 1px;
    height: 0;
    line-height: 0;
    font-size: 0;
    margin: 0;
    padding: 0;
    overflow: hidden;
    opacity: 0;
    pointer-events: none;
  }
</style>
</head>
<body>
<div id="lingo-viewport">
  <div id="lingo-under-clip" class="lingo-page-clip">
    <article id="lingo-under-content" class="lingo-content-layer"></article>
  </div>
  <div id="lingo-under-dim"></div>
  <div id="lingo-top-clip" class="lingo-page-clip">
    <article id="lingo-content" class="lingo-content-layer">
$chapterBodyHtml
      <span id="__lingo_end_sentinel"></span>
    </article>
  </div>
  <div id="lingo-edge-shadow"></div>
  <div id="lingo-curl-back"></div>
</div>

<script>
(function() {
  window.__lingoTapEnabled = $tapEnabled;
  window.__lingoDoubleTapMode = '$effectiveDoubleTapMode';
  window.__lingoHighlightEnabled = $highlightEnabled;
  window.__lingoDueWords = new Set($dueJson);
  window.__lingoLearningWords = new Set($learningJson);
  window.__lingoDuePhrases = $duePhrasesJson;
  window.__lingoLearningPhrases = $learningPhrasesJson;
  window.__lingoPopupOpen = false;
  window.__lingoPageTurnMode = '$turnMode';
  window.__lingoBookLang = '$safeLang';

  var viewportEl = document.getElementById('lingo-viewport');
  var underClipEl = document.getElementById('lingo-under-clip');
  var underContentEl = document.getElementById('lingo-under-content');
  var underDimEl = document.getElementById('lingo-under-dim');
  var topClipEl = document.getElementById('lingo-top-clip');
  var contentEl = document.getElementById('lingo-content');
  var edgeShadowEl = document.getElementById('lingo-edge-shadow');
  var curlBackEl = document.getElementById('lingo-curl-back');
  var endSentinel = document.getElementById('__lingo_end_sentinel');

  var currentPage = 0;
  var totalPages = 1;
  var pageWidth = Math.max(1, window.innerWidth);
  var currentMarginPx = ${settings.horizontalMarginDp};
  var extraBottomInsetPx = 0;

  var ttsFollowActive = true;
  var ttsSpokenStartPage = -1;
  var ttsSpokenEndPage = -1;
  var ttsHighlightToken = 0;
  var ttsMidPageTimers = [];
  var lastTtsSentenceIndex = -1;
  var pageExplicitlyPositioned = false;

  function clearTtsMidPageTimers() {
    for (var i = 0; i < ttsMidPageTimers.length; i++) {
      clearTimeout(ttsMidPageTimers[i]);
    }
    ttsMidPageTimers = [];
  }

  function setTtsFollowInternal(following) {
    var next = !!following;
    var changed = (ttsFollowActive !== next);
    ttsFollowActive = next;
    if (!next) {
      clearTtsMidPageTimers();
    }
    if (changed && window.LingoBridge && window.LingoBridge.onTtsFollowChanged) {
      window.LingoBridge.onTtsFollowChanged(next);
    }
  }

  function handleUserPageLanded(targetPage) {
    pageExplicitlyPositioned = true;
    if (ttsSpokenStartPage >= 0) {
      var onSpoken = (targetPage >= ttsSpokenStartPage && targetPage <= ttsSpokenEndPage);
      setTtsFollowInternal(onSpoken);
    }
  }

  window.setTtsFollow = function(follow, jumpNow) {
    var next = !!follow;
    ttsFollowActive = next;
    if (!next) {
      clearTtsMidPageTimers();
    } else if (jumpNow) {
      repositionToActiveTtsSpan(true);
    }
  };

  // Animation state (pure rAF for silky 60/120fps, zero stutter)
  var animRafId = 0;
  var dragRafId = 0;
  var isAnimating = false;
  var pendingDragDx = 0;
  var activeDragDir = 0; // -1 = dragging left (to next page), +1 = dragging right (to prev page)
  var underLayerDirty = true;

  function syncUnderContent() {
    underLayerDirty = true;
  }

  function flushUnderContentIfNeeded() {
    if (!underLayerDirty || !underContentEl || !contentEl) return;
    underLayerDirty = false;
    var vh = Math.max(200, window.innerHeight);
    var colW = Math.max(120, pageWidth - 2 * currentMarginPx);
    applyColumnGeometryTo(underContentEl, pageWidth, vh, colW, currentMarginPx);
    underContentEl.innerHTML = contentEl.innerHTML;
    var dup = underContentEl.querySelector('#__lingo_end_sentinel');
    if (dup) dup.removeAttribute('id');
  }

  var LETTER_RE = /[A-Za-z\u00C0-\u024F\u1E00-\u1EFF\u0400-\u04FF\u3005\u3040-\u309F\u30A0-\u30FF\u30FC\u3400-\u9FFF\uF900-\uFAFF\uAC00-\uD7AF]/;
  var WORD_CHAR_RE = /[A-Za-z\u00C0-\u024F\u1E00-\u1EFF\u0400-\u04FF\u3005\u3040-\u309F\u30A0-\u30FF\u30FC\u3400-\u9FFF\uF900-\uFAFF\uAC00-\uD7AF'\-\u2019]/;
  var CJK_KANA_RE = /[\u3005\u3040-\u309F\u30A0-\u30FF\u30FC\u3400-\u9FFF\uF900-\uFAFF]/;
  var SINGLE_CHAR_VALID_RE = /[\u3400-\u9FFF\uF900-\uFAFF\uAC00-\uD7AF]/;
  var segmenterCache = {};

  function getWordSegmenter(lang) {
    var key = (lang || window.__lingoBookLang || 'ja').toLowerCase();
    if (segmenterCache[key] !== undefined) return segmenterCache[key];
    try {
      if (typeof Intl !== 'undefined' && Intl.Segmenter) {
        segmenterCache[key] = new Intl.Segmenter(key, { granularity: 'word' });
        return segmenterCache[key];
      }
    } catch (e) {}
    segmenterCache[key] = null;
    return null;
  }

  window.setBookLanguage = function(lang) {
    window.__lingoBookLang = (lang || 'en').toLowerCase();
    document.documentElement.lang = window.__lingoBookLang;
  };

  function isWordChar(ch) {
    return !!ch && WORD_CHAR_RE.test(ch);
  }

  function hasActiveSelection() {
    var sel = window.getSelection();
    return !!(sel && !sel.isCollapsed && sel.toString().trim().length > 0);
  }

  function unwrapSpan(sp) {
    var p = sp.parentNode;
    if (!p) return;
    while (sp.firstChild) {
      p.insertBefore(sp.firstChild, sp);
    }
    p.removeChild(sp);
    p.normalize();
  }

  function clearTapHighlight() {
    if (!contentEl) return;
    var activeSpans = contentEl.querySelectorAll('span.lingo-tap-active');
    for (var i = 0; i < activeSpans.length; i++) {
      unwrapSpan(activeSpans[i]);
    }
    syncUnderContent();
  }
  window.clearTapHighlight = clearTapHighlight;

  function showTapHighlight(range) {
    clearTapHighlight();
    if (!range) return;
    try {
      var sp = document.createElement('span');
      sp.className = 'lingo-tap-active';
      range.surroundContents(sp);
    } catch (err) {}
  }

  // ---- Column Geometry & Exact Page Counting ----

  function applyColumnGeometryTo(el, vw, vh, colW, margin) {
    el.style.width = vw + 'px';
    el.style.height = Math.max(160, vh - 58 - extraBottomInsetPx) + 'px';
    el.style.paddingLeft = margin + 'px';
    el.style.paddingRight = margin + 'px';
    el.style.columnWidth = colW + 'px';
    el.style.columnGap = (2 * margin) + 'px';
  }

  function applyColumnGeometry() {
    pageWidth = Math.max(1, window.innerWidth);
    var vh = Math.max(200, window.innerHeight);
    var colW = Math.max(120, pageWidth - 2 * currentMarginPx);
    applyColumnGeometryTo(contentEl, pageWidth, vh, colW, currentMarginPx);
    if (!underLayerDirty) {
      applyColumnGeometryTo(underContentEl, pageWidth, vh, colW, currentMarginPx);
    }
  }

  function computeTotalPages() {
    applyColumnGeometry();
    var contentRect = contentEl.getBoundingClientRect();
    var pages = 1;
    if (endSentinel) {
      var endRect = endSentinel.getBoundingClientRect();
      var relX = endRect.left - contentRect.left;
      if (relX >= 0) {
        pages = Math.floor((relX + 1) / pageWidth) + 1;
      }
    }
    var byScroll = Math.max(1, Math.round((contentEl.scrollWidth - 2) / pageWidth));
    if (byScroll > pages && (contentEl.scrollWidth - pages * pageWidth) > pageWidth * 0.25) {
      pages = byScroll;
    }
    totalPages = Math.max(1, pages);
    if (currentPage >= totalPages) currentPage = totalPages - 1;
    if (currentPage < 0) currentPage = 0;
  }

  function notifyPageChanged() {
    if (window.LingoBridge && window.LingoBridge.onPageChanged) {
      window.LingoBridge.onPageChanged(currentPage, totalPages);
    }
  }

  function resetVisualLayers() {
    topClipEl.style.transform = 'translate3d(0,0,0)';
    topClipEl.style.opacity = '1';
    contentEl.style.transform = 'translate3d(' + (-currentPage * pageWidth) + 'px,0,0)';
    underClipEl.style.visibility = 'hidden';
    underDimEl.style.display = 'none';
    underDimEl.style.opacity = '0';
    edgeShadowEl.style.display = 'none';
    curlBackEl.style.display = 'none';
    activeDragDir = 0;
  }

  function stopAnimations() {
    if (animRafId) {
      cancelAnimationFrame(animRafId);
      animRafId = 0;
    }
    if (dragRafId) {
      cancelAnimationFrame(dragRafId);
      dragRafId = 0;
    }
    isAnimating = false;
  }

  // Render a single frame of page turn progress for ALL 5 modes!
  // dir = -1 (going forward to currentPage+1), dir = +1 (going backward to currentPage-1)
  // offsetPx:
  //   for dir = -1: 0 (rest) -> -pageWidth (completed next page)
  //   for dir = +1: 0 (rest) -> +pageWidth (completed prev page)
  function renderTurnFrame(mode, dir, offsetPx) {
    var W = pageWidth;
    var clamped = dir < 0
      ? Math.max(-W, Math.min(0, offsetPx))
      : Math.max(0, Math.min(W, offsetPx));
    var progress = Math.abs(clamped) / W; // 0 .. 1

    if (mode === 'slide') {
      underClipEl.style.visibility = 'hidden';
      underDimEl.style.display = 'none';
      edgeShadowEl.style.display = 'none';
      curlBackEl.style.display = 'none';
      topClipEl.style.transform = 'translate3d(0,0,0)';
      topClipEl.style.opacity = '1';
      contentEl.style.transform = 'translate3d(' + (-currentPage * W + clamped) + 'px,0,0)';
      return;
    }

    if (mode === 'fade') {
      edgeShadowEl.style.display = 'none';
      curlBackEl.style.display = 'none';
      underDimEl.style.display = 'none';
      topClipEl.style.transform = 'translate3d(0,0,0)';
      topClipEl.style.opacity = String(Math.max(0, 1 - progress));
      return;
    }

    if (mode === 'cover' || mode === 'simulation') {
      // Top clip slides from 0 -> -W (next) OR from -W -> 0 (prev)
      var topX = dir < 0 ? clamped : (-W + clamped);
      topClipEl.style.transform = 'translate3d(' + topX + 'px,0,0)';
      topClipEl.style.opacity = '1';

      var edgeX = topX + W; // Right edge of the moving top page (0 .. W)

      if (mode === 'cover') {
        curlBackEl.style.display = 'none';
        underDimEl.style.display = 'block';
        // Subtle ambient shadow on underneath page that lifts cleanly as top page moves away
        var dimFactor = dir < 0 ? (1 - progress) : progress;
        underDimEl.style.opacity = String((dimFactor * 0.14).toFixed(3));

        edgeShadowEl.style.display = 'block';
        edgeShadowEl.style.transform = 'translate3d(' + edgeX + 'px,0,0)';
        edgeShadowEl.style.opacity = String(Math.sin(progress * Math.PI) * 0.9 + 0.1);
      } else {
        // SIMULATION: realistic paper curl lip + dynamic shadow + ambient depth
        edgeShadowEl.style.display = 'none';
        underDimEl.style.display = 'block';
        var simDim = dir < 0 ? (1 - progress) : progress;
        underDimEl.style.opacity = String((simDim * 0.22).toFixed(3));

        var curlW = Math.max(8, Math.round(Math.sin(progress * Math.PI) * 58));
        curlBackEl.style.display = 'block';
        curlBackEl.style.width = curlW + 'px';
        curlBackEl.style.transform = 'translate3d(' + (edgeX - Math.round(curlW * 0.35)) + 'px,0,0)';
        curlBackEl.style.opacity = String(Math.min(1, Math.sin(progress * Math.PI) * 1.45 + 0.12));
      }
      return;
    }
  }

  function prepareDualLayer(dir) {
    var mode = window.__lingoPageTurnMode;
    if (mode === 'slide' || mode === 'none') return;
    var targetPage = currentPage + (dir < 0 ? 1 : -1);
    if (targetPage < 0 || targetPage >= totalPages) return;

    flushUnderContentIfNeeded();
    underClipEl.style.visibility = 'visible';
    if (dir < 0) {
      // Forward: currentPage on top, nextPage underneath
      contentEl.style.transform = 'translate3d(' + (-currentPage * pageWidth) + 'px,0,0)';
      underContentEl.style.transform = 'translate3d(' + (-targetPage * pageWidth) + 'px,0,0)';
    } else {
      if (mode === 'fade') {
        contentEl.style.transform = 'translate3d(' + (-currentPage * pageWidth) + 'px,0,0)';
        underContentEl.style.transform = 'translate3d(' + (-targetPage * pageWidth) + 'px,0,0)';
      } else {
        // Backward cover/simulation: prevPage slides IN on top over stationary currentPage underneath
        contentEl.style.transform = 'translate3d(' + (-targetPage * pageWidth) + 'px,0,0)';
        underContentEl.style.transform = 'translate3d(' + (-currentPage * pageWidth) + 'px,0,0)';
      }
    }
  }

  function animateTurn(mode, dir, startOffset, endOffset, commitTargetPage, durationMs) {
    stopAnimations();
    isAnimating = true;

    if (mode === 'none' || durationMs <= 0) {
      if (commitTargetPage !== null) currentPage = commitTargetPage;
      resetVisualLayers();
      isAnimating = false;
      if (commitTargetPage !== null) notifyPageChanged();
      return;
    }

    var startTime = performance.now();
    function step(now) {
      var elapsed = now - startTime;
      var t = Math.min(1, elapsed / durationMs);
      // Smooth quartic/cubic deceleration curve (silk-smooth, zero bounce stutter)
      var eased = 1 - Math.pow(1 - t, 3.2);
      var currentOffset = startOffset + (endOffset - startOffset) * eased;
      renderTurnFrame(mode, dir, currentOffset);

      if (t < 1) {
        animRafId = requestAnimationFrame(step);
      } else {
        animRafId = 0;
        if (commitTargetPage !== null) {
          currentPage = commitTargetPage;
        }
        resetVisualLayers();
        isAnimating = false;
        // Notify Android AFTER animation completes so Compose/SQLite never causes frame jank!
        if (commitTargetPage !== null) {
          setTimeout(notifyPageChanged, 16);
        }
      }
    }
    animRafId = requestAnimationFrame(step);
  }

  function goToPage(pageIdx, animated, isUserAction) {
    stopAnimations();
    clearTapHighlight();
    pageExplicitlyPositioned = true;
    var target = Math.max(0, Math.min(totalPages - 1, pageIdx));
    if (isUserAction === true) {
      handleUserPageLanded(target);
    }
    if (!animated || target === currentPage || window.__lingoPageTurnMode === 'none') {
      currentPage = target;
      resetVisualLayers();
      notifyPageChanged();
      return;
    }
    var dir = target > currentPage ? -1 : 1;
    var mode = window.__lingoPageTurnMode;
    if (Math.abs(target - currentPage) === 1 && mode !== 'slide') {
      prepareDualLayer(dir);
      var dur = mode === 'simulation' ? 300 : (mode === 'fade' ? 220 : 260);
      animateTurn(mode, dir, 0, dir < 0 ? -pageWidth : pageWidth, target, dur);
    } else if (Math.abs(target - currentPage) === 1) {
      animateTurn('slide', dir, 0, dir < 0 ? -pageWidth : pageWidth, target, 250);
    } else {
      currentPage = target;
      resetVisualLayers();
      notifyPageChanged();
    }
  }
  window.goToPage = goToPage;

  function nextPage(isUserAction) {
    if (isAnimating) return;
    var userDriven = (isUserAction !== false);
    if (currentPage < totalPages - 1) {
      goToPage(currentPage + 1, true, userDriven);
    } else {
      resetVisualLayers();
      if (window.LingoBridge && window.LingoBridge.onRequestNextChapter) {
        window.LingoBridge.onRequestNextChapter();
      }
    }
  }
  window.nextPage = nextPage;

  function prevPage(isUserAction) {
    if (isAnimating) return;
    var userDriven = (isUserAction !== false);
    if (currentPage > 0) {
      goToPage(currentPage - 1, true, userDriven);
    } else {
      resetVisualLayers();
      if (window.LingoBridge && window.LingoBridge.onRequestPrevChapter) {
        window.LingoBridge.onRequestPrevChapter();
      }
    }
  }
  window.prevPage = prevPage;

  function relayoutPages(preserveRatio) {
    stopAnimations();
    var ratio = typeof preserveRatio === 'number'
      ? preserveRatio
      : (totalPages <= 1 ? 0 : currentPage / (totalPages - 1));
    computeTotalPages();
    if (ratio < 0) {
      currentPage = totalPages - 1;
    } else {
      currentPage = Math.max(0, Math.min(totalPages - 1, Math.round(ratio * (totalPages - 1))));
    }
    resetVisualLayers();
    notifyPageChanged();
  }
  window.relayoutPages = relayoutPages;

  // ---- Word Lookup & Sentence Extraction ----

  function extractSentence(node, wordStartText) {
    var block = node;
    while (block && block !== contentEl) {
      if (block.nodeType === 1) {
        var tag = block.tagName;
        if (tag === 'P' || tag === 'LI' || tag === 'BLOCKQUOTE' || tag === 'TD' || tag === 'H1' || tag === 'H2' || tag === 'H3' || tag === 'DIV') {
          break;
        }
      }
      block = block.parentNode;
    }
    var full = (block && block.innerText ? block.innerText : (node.textContent || '')).replace(/\s+/g, ' ').trim();
    if (!full) return '';
    if (full.length <= 220) return full;

    var needle = (wordStartText || '').trim();
    var pos = needle ? full.toLowerCase().indexOf(needle.toLowerCase()) : 0;
    if (pos < 0) pos = 0;

    var start = pos;
    while (start > 0 && !/[.!?。！？\n]/.test(full.charAt(start - 1))) start--;
    var end = pos + needle.length;
    while (end < full.length && !/[.!?。！？\n]/.test(full.charAt(end))) end++;
    if (end < full.length) end++;
    var sentence = full.slice(start, end).trim();
    if (sentence.length > 280) sentence = sentence.slice(0, 277) + '...';
    return sentence;
  }

  function getCaretRange(x, y) {
    if (document.caretRangeFromPoint) {
      return document.caretRangeFromPoint(x, y);
    }
    if (document.caretPositionFromPoint) {
      var pos = document.caretPositionFromPoint(x, y);
      if (pos) {
        var r = document.createRange();
        r.setStart(pos.offsetNode, pos.offset);
        r.collapse(true);
        return r;
      }
    }
    return null;
  }

  function findWordAtPoint(x, y) {
    var range = getCaretRange(x, y);
    if (!range || !range.startContainer || range.startContainer.nodeType !== 3) {
      return null;
    }
    var textNode = range.startContainer;
    if (textNode.parentNode && (textNode.parentNode.tagName === 'RT' || textNode.parentNode.tagName === 'RP')) {
      return null;
    }
    var text = textNode.nodeValue || '';
    var offset = range.startOffset;
    if (offset >= text.length && offset > 0) offset = text.length - 1;
    if (!isWordChar(text.charAt(offset))) {
      if (offset > 0 && isWordChar(text.charAt(offset - 1))) {
        offset = offset - 1;
      } else {
        return null;
      }
    }

    var start = offset;
    var end = offset + 1;
    var tappedCh = text.charAt(offset);
    var bookLang = window.__lingoBookLang || 'en';

    if (CJK_KANA_RE.test(tappedCh)) {
      // High-precision <0.1ms CJK / Japanese word segmentation around tap offset
      var segLang = (bookLang === 'zh' || bookLang === 'ja') ? bookLang : 'ja';
      var seg = getWordSegmenter(segLang);
      var foundSeg = false;
      if (seg) {
        var winStart = Math.max(0, offset - 36);
        var winEnd = Math.min(text.length, offset + 36);
        var slice = text.slice(winStart, winEnd);
        var relOffset = offset - winStart;
        var iter = seg.segment(slice);
        var segments = Array.from(iter);
        for (var si = 0; si < segments.length; si++) {
          var s = segments[si];
          var sEnd = s.index + s.segment.length;
          if (relOffset >= s.index && relOffset < sEnd) {
            if (!s.isWordLike && !LETTER_RE.test(s.segment)) return null;
            start = winStart + s.index;
            end = winStart + sEnd;
            // Attach short polite/auxiliary verb ending in Japanese (e.g. 読み+ます -> 読みます) so morphological analyzer gets full context
            if (segLang === 'ja' && si + 1 < segments.length) {
              var nxt = segments[si + 1];
              if (/^(?:ます|ました|ません|ない|なかった|たい|て|た|れる|られる)${'$'}/.test(nxt.segment) && /[\u3400-\u9FFF]/.test(s.segment)) {
                end = winStart + nxt.index + nxt.segment.length;
              }
            }
            foundSeg = true;
            break;
          }
        }
      }
      if (!foundSeg) {
        // Fallback script-run grouping when Intl.Segmenter is unavailable
        var isKata = /[\u30A0-\u30FF\u30FC]/.test(tappedCh);
        var isKanji = /[\u3400-\u9FFF\u3005]/.test(tappedCh);
        var runRe = isKata ? /[\u30A0-\u30FF\u30FC]/ : (isKanji ? /[\u3400-\u9FFF\u3005]/ : /[\u3040-\u309F]/);
        start = offset;
        end = offset + 1;
        while (start > 0 && (end - start) < 6 && runRe.test(text.charAt(start - 1))) start--;
        while (end < text.length && (end - start) < 6 && runRe.test(text.charAt(end))) end++;
      }
    } else {
      // Space-delimited alphabetic scripts (EN, DE, ES, FR, PT, IT, RU, KO)
      start = offset;
      end = offset;
      while (start > 0 && isWordChar(text.charAt(start - 1))) start--;
      while (end < text.length && isWordChar(text.charAt(end))) end++;

      // Smart French/Italian elision split: tapping "amour" in "l'amour" or "d'accord" highlights root word cleanly
      var candidateSlice = text.slice(start, end);
      var elisionMatch = candidateSlice.match(/^(l|d|j|m|n|s|t|c|qu)['\u2019](.{2,})${'$'}/i);
      if (elisionMatch) {
        var prefixLen = elisionMatch[1].length + 1;
        if (offset >= start + prefixLen) {
          start = start + prefixLen;
        }
      }
    }

    var rawWord = text.slice(start, end).replace(/^['\-\u2019]+|['\-\u2019]+$/g, '');
    if (!rawWord || !LETTER_RE.test(rawWord)) return null;

    var wordRange = document.createRange();
    wordRange.setStart(textNode, start);
    wordRange.setEnd(textNode, end);

    var rect = wordRange.getBoundingClientRect();
    var padX = 16, padY = 14;
    if (x < rect.left - padX || x > rect.right + padX || y < rect.top - padY || y > rect.bottom + padY) {
      return null;
    }

    return {
      word: rawWord,
      range: wordRange,
      sentence: extractSentence(textNode, rawWord)
    };
  }

  function findSentenceAtPoint(x, y) {
    var range = getCaretRange(x, y);
    if (!range || !range.startContainer || range.startContainer.nodeType !== 3) {
      return null;
    }
    var textNode = range.startContainer;
    if (textNode.parentNode && (textNode.parentNode.tagName === 'RT' || textNode.parentNode.tagName === 'RP')) {
      return null;
    }
    var raw = textNode.nodeValue || '';
    if (!raw.trim()) return null;
    var offset = range.startOffset;
    if (offset >= raw.length && offset > 0) offset = raw.length - 1;
    var charRange = document.createRange();
    charRange.setStart(textNode, offset);
    charRange.setEnd(textNode, Math.min(raw.length, offset + 1));
    var rect = charRange.getBoundingClientRect();
    var padX = 24, padY = 18;
    if (x < rect.left - padX || x > rect.right + padX || y < rect.top - padY || y > rect.bottom + padY) {
      return null;
    }

    var index = buildReadableLinearIndex();
    var total = index.fullNorm.length;
    if (!total) return null;
    var co = resolveCharOffset(index, textNode, offset);
    if (co < 0) return null;

    var fullNorm = index.fullNorm;
    var sStart = co;
    while (sStart > 0 && !/[.!?。！？\n]/.test(fullNorm.charAt(sStart - 1))) {
      sStart--;
    }
    while (sStart < co && /[\s"'”’」』）)]/.test(fullNorm.charAt(sStart))) {
      sStart++;
    }
    var sEnd = co + 1;
    while (sEnd < fullNorm.length && !/[.!?。！？\n]/.test(fullNorm.charAt(sEnd - 1))) {
      sEnd++;
    }
    var sentence = fullNorm.slice(sStart, sEnd).trim();
    if (sentence.length < 2) {
      sentence = fullNorm.slice(co, co + 48).trim();
    }
    if (!sentence) return null;
    return {
      sentence: sentence,
      charOffset: sStart,
      totalChars: total
    };
  }

  // ---- Gesture Engine: Smooth Swipe + Single-Tap Page/Menu + Double-Tap Word Lookup ----

  var touchStartX = 0, touchStartY = 0, touchStartTime = 0;
  var touchLastX = 0, touchLastY = 0;
  var touchMoved = false;
  var isDraggingPage = false;

  // Double-tap disambiguation state
  var lastTapTime = 0, lastTapX = 0, lastTapY = 0;
  var singleTapTimer = null;

  function cancelPendingSingleTap() {
    if (singleTapTimer) {
      clearTimeout(singleTapTimer);
      singleTapTimer = null;
    }
  }

  function scheduleDragRender() {
    if (dragRafId) return;
    dragRafId = requestAnimationFrame(function() {
      dragRafId = 0;
      if (!isDraggingPage) return;
      var mode = window.__lingoPageTurnMode;
      var dx = pendingDragDx;
      var desiredDir = dx < 0 ? -1 : 1;

      if (mode === 'none') return;

      // Boundary check: soft elastic bounce at chapter ends
      var atStart = (currentPage === 0 && desiredDir > 0);
      var atEnd = (currentPage === totalPages - 1 && desiredDir < 0);

      if (atStart || atEnd) {
        if (activeDragDir !== 0) {
          resetVisualLayers();
        }
        contentEl.style.transform = 'translate3d(' + (-currentPage * pageWidth + dx * 0.28) + 'px,0,0)';
        return;
      }

      if (activeDragDir !== desiredDir) {
        activeDragDir = desiredDir;
        prepareDualLayer(desiredDir);
      }

      renderTurnFrame(mode, desiredDir, dx);
    });
  }

  viewportEl.addEventListener('touchstart', function(e) {
    if (e.touches.length !== 1) return;
    if (hasActiveSelection() || isAnimating) {
      isDraggingPage = false;
      return;
    }
    touchStartX = e.touches[0].clientX;
    touchStartY = e.touches[0].clientY;
    touchLastX = touchStartX;
    touchLastY = touchStartY;
    touchStartTime = Date.now();
    touchMoved = false;
    isDraggingPage = false;
    pendingDragDx = 0;
    activeDragDir = 0;
  }, { passive: true });

  viewportEl.addEventListener('touchmove', function(e) {
    if (e.touches.length !== 1) return;
    if (hasActiveSelection() || isAnimating) {
      isDraggingPage = false;
      return;
    }
    var x = e.touches[0].clientX;
    var y = e.touches[0].clientY;
    var dx = x - touchStartX;
    var dy = y - touchStartY;
    touchLastX = x;
    touchLastY = y;

    if (Math.abs(dx) > 9 || Math.abs(dy) > 9) {
      touchMoved = true;
      cancelPendingSingleTap();
    }

    if (!isDraggingPage && Math.abs(dx) > 10 && Math.abs(dx) > Math.abs(dy) * 1.05) {
      isDraggingPage = true;
      clearTapHighlight();
      if (window.__lingoPopupOpen && window.LingoBridge) {
        window.LingoBridge.onBlankTapped();
      }
    }

    if (isDraggingPage) {
      e.preventDefault();
      pendingDragDx = dx;
      scheduleDragRender();
    } else if (Math.abs(dy) > 10) {
      e.preventDefault();
    }
  }, { passive: false });

  function handleSingleTapAction(x, y) {
    clearTapHighlight();
    if (window.__lingoPopupOpen || y < 34) {
      if (window.LingoBridge) window.LingoBridge.onBlankTapped();
      return;
    }
    var w = Math.max(1, window.innerWidth);
    if (x < w * 0.30) {
      prevPage();
    } else if (x > w * 0.70) {
      nextPage();
    } else {
      if (window.LingoBridge) window.LingoBridge.onBlankTapped();
    }
  }

  viewportEl.addEventListener('touchend', function(e) {
    if (isDraggingPage) {
      isDraggingPage = false;
      if (dragRafId) {
        cancelAnimationFrame(dragRafId);
        dragRafId = 0;
      }

      var dx = touchLastX - touchStartX;
      var dt = Math.max(1, Date.now() - touchStartTime);
      var velocity = Math.abs(dx) / dt; // px/ms
      var mode = window.__lingoPageTurnMode;
      var shouldTurn = Math.abs(dx) > pageWidth * 0.16 || (Math.abs(dx) > 22 && velocity > 0.28);

      var dir = dx < 0 ? -1 : 1;
      var atStart = (currentPage === 0 && dir > 0);
      var atEnd = (currentPage === totalPages - 1 && dir < 0);

      if (shouldTurn && (atStart || atEnd)) {
        resetVisualLayers();
        if (atEnd) {
          if (window.LingoBridge && window.LingoBridge.onRequestNextChapter) {
            window.LingoBridge.onRequestNextChapter();
          }
        } else {
          if (window.LingoBridge && window.LingoBridge.onRequestPrevChapter) {
            window.LingoBridge.onRequestPrevChapter();
          }
        }
        return;
      }

      if (atStart || atEnd) {
        // Spring back elastic boundary cleanly
        animateTurn('slide', dir, dx * 0.28, 0, null, 180);
        return;
      }

      if (mode === 'none') {
        if (shouldTurn) {
          var nextPageNone = currentPage + (dir < 0 ? 1 : -1);
          currentPage = nextPageNone;
          resetVisualLayers();
          handleUserPageLanded(nextPageNone);
          notifyPageChanged();
        } else {
          resetVisualLayers();
        }
        return;
      }

      if (activeDragDir !== dir) {
        activeDragDir = dir;
        prepareDualLayer(dir);
      }

      if (shouldTurn) {
        var targetPage = currentPage + (dir < 0 ? 1 : -1);
        handleUserPageLanded(targetPage);
        var remainingRatio = Math.max(0.25, 1 - Math.abs(dx) / pageWidth);
        var baseDur = mode === 'simulation' ? 280 : (mode === 'fade' ? 200 : 240);
        var dur = Math.max(110, Math.round(baseDur * remainingRatio));
        animateTurn(mode, dir, dx, dir < 0 ? -pageWidth : pageWidth, targetPage, dur);
      } else {
        var cancelDur = Math.max(110, Math.round(200 * (Math.abs(dx) / pageWidth)));
        animateTurn(mode, dir, dx, 0, null, cancelDur);
      }
      return;
    }

    // Tap / Double-tap handling (only for quick touches without drag or active selection)
    var touchDuration = Date.now() - touchStartTime;
    if (touchMoved || touchDuration > 320 || hasActiveSelection() || isAnimating) {
      return;
    }

    var now = Date.now();
    var tapX = touchLastX;
    var tapY = touchLastY;
    var distSq = (tapX - lastTapX) * (tapX - lastTapX) + (tapY - lastTapY) * (tapY - lastTapY);

    if (now - lastTapTime < 280 && distSq < 44 * 44) {
      // ---- DOUBLE TAP DETECTED ----
      cancelPendingSingleTap();
      lastTapTime = 0;

      if (window.__lingoDoubleTapMode === 'read') {
        var sentHit = findSentenceAtPoint(tapX, tapY);
        if (sentHit) {
          e.preventDefault();
          setTimeout(function() {
            var s = window.getSelection();
            if (s && !s.isCollapsed) s.removeAllRanges();
          }, 25);
          if (window.LingoBridge && window.LingoBridge.onSentenceDoubleTapped) {
            window.LingoBridge.onSentenceDoubleTapped(sentHit.sentence, sentHit.charOffset, sentHit.totalChars);
          }
          return;
        }
      } else if (window.__lingoDoubleTapMode === 'lookup') {
        var hit = findWordAtPoint(tapX, tapY);
        if (hit) {
          e.preventDefault();
          showTapHighlight(hit.range);
          // Clear any accidental native browser selection triggered by double-tap
          setTimeout(function() {
            var s = window.getSelection();
            if (s && !s.isCollapsed) s.removeAllRanges();
          }, 25);
          if (window.LingoBridge) {
            window.LingoBridge.onWordTapped(hit.word, hit.sentence);
          }
          return;
        }
      }
      // Double-tap on blank space toggles menu
      if (window.LingoBridge) window.LingoBridge.onBlankTapped();
      return;
    }

    // First tap: if blank/margin area (no word/sentence under finger), act IMMEDIATELY in 0ms!
    // Only wait briefly (175ms) when finger directly hit text in an active double-tap mode.
    lastTapTime = now;
    lastTapX = tapX;
    lastTapY = tapY;

    if (window.__lingoPopupOpen || tapY < 34 || window.__lingoDoubleTapMode === 'none') {
      handleSingleTapAction(tapX, tapY);
      lastTapTime = 0;
    } else {
      var probeHit = window.__lingoDoubleTapMode === 'read'
        ? findSentenceAtPoint(tapX, tapY)
        : findWordAtPoint(tapX, tapY);
      if (!probeHit) {
        handleSingleTapAction(tapX, tapY);
        lastTapTime = 0;
      } else {
        cancelPendingSingleTap();
        singleTapTimer = setTimeout(function() {
          singleTapTimer = null;
          handleSingleTapAction(tapX, tapY);
        }, 175);
      }
    }
  }, { passive: false });

  viewportEl.addEventListener('touchcancel', function() {
    cancelPendingSingleTap();
    if (isDraggingPage) {
      isDraggingPage = false;
      resetVisualLayers();
    }
  }, { passive: true });

  // Prevent browser default dblclick zoom/text-highlight flicker when double-tap gesture is active
  document.addEventListener('dblclick', function(e) {
    if (window.__lingoDoubleTapMode !== 'none') {
      e.preventDefault();
    }
  }, false);

  // ---- Selection Change Reporting (长按划词 / 划句翻译) ----

  var selTimer = null;
  document.addEventListener('selectionchange', function() {
    clearTimeout(selTimer);
    selTimer = setTimeout(function() {
      var sel = window.getSelection();
      var text = sel ? sel.toString().trim() : '';
      if (text.length >= 2) {
        clearTapHighlight();
        cancelPendingSingleTap();
        var anchor = sel.anchorNode || contentEl;
        var sentence = extractSentence(anchor, text);
        if (window.LingoBridge) {
          window.LingoBridge.onSelectionChanged(text, sentence);
        }
      } else {
        if (window.LingoBridge) {
          window.LingoBridge.onSelectionCleared();
        }
      }
    }, 180);
  });

  window.getSelectedWithContext = function() {
    var sel = window.getSelection();
    var text = sel ? sel.toString().trim() : '';
    if (!text) return JSON.stringify({ text: '', sentence: '' });
    var sentence = extractSentence(sel.anchorNode || contentEl, text);
    return JSON.stringify({ text: text, sentence: sentence });
  };

  window.clearSelection = function() {
    var sel = window.getSelection();
    if (sel) sel.removeAllRanges();
    clearTapHighlight();
  };

  // ---- Live Style / Mode Updates without Reload ----

  window.applyStyle = function(bg, fg, muted, accent, quoteBg, fontSize, lineHeight, fontFamily, hMargin, tapEnabled, pageTurnMode, doubleTapMode) {
    var prevRatio = totalPages <= 1 ? 0 : currentPage / (totalPages - 1);
    var root = document.documentElement.style;
    root.setProperty('--bg', bg);
    root.setProperty('--fg', fg);
    root.setProperty('--muted', muted);
    root.setProperty('--accent', accent);
    root.setProperty('--quote-bg', quoteBg);
    root.setProperty('--font-size', fontSize + 'px');
    root.setProperty('--line-height', String(lineHeight));
    root.setProperty('--font-family', fontFamily);
    root.setProperty('--h-margin', hMargin + 'px');
    currentMarginPx = hMargin;
    window.__lingoDoubleTapMode = doubleTapMode || (tapEnabled ? 'lookup' : 'none');
    window.__lingoTapEnabled = (window.__lingoDoubleTapMode !== 'none');
    if (pageTurnMode) window.__lingoPageTurnMode = pageTurnMode;
    requestAnimationFrame(function() {
      relayoutPages(prevRatio);
    });
  };

  window.setAudiobookBottomInset = function(extraPx) {
    var nextInset = Math.max(0, Number(extraPx) || 0);
    if (nextInset === extraBottomInsetPx) return;
    var prevRatio = totalPages <= 1 ? 0 : currentPage / (totalPages - 1);
    extraBottomInsetPx = nextInset;
    syncUnderContent();
    requestAnimationFrame(function() {
      relayoutPages(prevRatio);
      if (ttsFollowActive && ttsSpokenStartPage >= 0 && !isDraggingPage) {
        repositionToActiveTtsSpan(false);
      }
    });
  };

  // ---- Graded Multilingual Vocabulary Highlighting (Time-Sliced <= 4.5ms/frame for 120fps!) ----

  var highlightTaskToken = 0;
  var highlightRafId = 0;
  var KO_PARTICLES = ['에서','에게','한테','으로','부터','까지','처럼','보다','하고','이나','은','는','이','가','을','를','에','의','도','로','와','과','만'];
  var ALPHA_WORD_GLOB_RE = /[A-Za-z\u00C0-\u024F\u1E00-\u1EFF\u0400-\u04FF\uAC00-\uD7AF]+(?:['\-\u2019][A-Za-z\u00C0-\u024F\u1E00-\u1EFF\u0400-\u04FF\uAC00-\uD7AF]+)*/g;

  function clearVocabHighlightsOn(rootEl) {
    var marks = rootEl.querySelectorAll('span.lingo-vocab, span.lingo-vocab-due');
    for (var i = 0; i < marks.length; i++) {
      unwrapSpan(marks[i]);
    }
  }

  function escapeRegExp(s) {
    return s.replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\${'$'}&');
  }

  function lookupWordClass(rawWord, dueSet, learnSet) {
    var wl = rawWord.toLowerCase().replace(/\u2019/g, "'").replace(/'s$/, '');
    if (wl.length < 2 && !SINGLE_CHAR_VALID_RE.test(wl)) return null;
    if (dueSet.has(wl)) return 'lingo-vocab-due';
    if (learnSet.has(wl)) return 'lingo-vocab';

    // French / Italian elision prefix (l'amour -> amour, d'accord -> accord)
    var elMatch = wl.match(/^(?:l|d|j|m|n|s|t|c|qu)'(.{2,})${'$'}/);
    if (elMatch) {
      var stem = elMatch[1];
      if (dueSet.has(stem)) return 'lingo-vocab-due';
      if (learnSet.has(stem)) return 'lingo-vocab';
    }

    // Korean particle stripping (도서관에서 -> 도서관)
    if (/[\uAC00-\uD7AF]/.test(wl) && wl.length >= 2) {
      for (var ki = 0; ki < KO_PARTICLES.length; ki++) {
        var kp = KO_PARTICLES[ki];
        if (wl.length > kp.length && wl.endsWith(kp)) {
          var kStem = wl.slice(0, -kp.length);
          if (dueSet.has(kStem)) return 'lingo-vocab-due';
          if (learnSet.has(kStem)) return 'lingo-vocab';
        }
      }
    }

    // Safe regular plural fallback for alphabetic words >= 5 chars without homonym risk
    if (wl.length >= 5) {
      var cands = [];
      if (wl.endsWith('ies')) {
        cands.push(wl.slice(0, -3) + 'y');
      } else if (wl.endsWith('es') && /(?:s|x|z|ch|sh)es$/.test(wl)) {
        cands.push(wl.slice(0, -2));
      } else if (wl.endsWith('s') && !/(?:ss|us|is|as|os)$/.test(wl)) {
        cands.push(wl.slice(0, -1));
      }
      for (var i = 0; i < cands.length; i++) {
        var c = cands[i];
        if (c.length >= 3) {
          if (dueSet.has(c)) return 'lingo-vocab-due';
          if (learnSet.has(c)) return 'lingo-vocab';
        }
      }
    }
    return null;
  }

  function highlightSingleTextNode(textNode, dueSet, learnSet) {
    if (!textNode || !textNode.parentNode) return;
    var text = textNode.nodeValue;
    if (!text) return;

    var hasCjk = CJK_KANA_RE.test(text);
    var lastIdx = 0;
    var frag = null;

    function emitMatch(mStart, mEnd, wordStr, cls) {
      if (!frag) frag = document.createDocumentFragment();
      if (mStart > lastIdx) {
        frag.appendChild(document.createTextNode(text.slice(lastIdx, mStart)));
      }
      var sp = document.createElement('span');
      sp.className = cls;
      sp.textContent = wordStr;
      frag.appendChild(sp);
      lastIdx = mEnd;
    }

    if (hasCjk) {
      var segLang = (window.__lingoBookLang === 'zh' || window.__lingoBookLang === 'ja') ? window.__lingoBookLang : 'ja';
      var seg = getWordSegmenter(segLang);
      if (seg) {
        var iter = seg.segment(text);
        var cur = iter.next();
        while (!cur.done) {
          var item = cur.value;
          if (item.isWordLike || LETTER_RE.test(item.segment)) {
            var cls = lookupWordClass(item.segment, dueSet, learnSet);
            if (cls) {
              emitMatch(item.index, item.index + item.segment.length, item.segment, cls);
            }
          }
          cur = iter.next();
        }
      }
    } else {
      ALPHA_WORD_GLOB_RE.lastIndex = 0;
      var match;
      while ((match = ALPHA_WORD_GLOB_RE.exec(text)) !== null) {
        var w = match[0];
        var aCls = lookupWordClass(w, dueSet, learnSet);
        if (aCls) {
          emitMatch(match.index, match.index + w.length, w, aCls);
        }
      }
    }

    if (frag) {
      if (lastIdx < text.length) {
        frag.appendChild(document.createTextNode(text.slice(lastIdx)));
      }
      textNode.parentNode.replaceChild(frag, textNode);
    }
  }

  function collectTextNodes() {
    var walker = document.createTreeWalker(contentEl, NodeFilter.SHOW_TEXT, {
      acceptNode: function(node) {
        if (!node.nodeValue || !LETTER_RE.test(node.nodeValue)) return NodeFilter.FILTER_REJECT;
        var p = node.parentNode;
        if (!p) return NodeFilter.FILTER_REJECT;
        var tag = p.tagName;
        if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'CODE' || tag === 'PRE' || tag === 'RT' || tag === 'RP') {
          return NodeFilter.FILTER_REJECT;
        }
        if (p.classList && (p.classList.contains('lingo-vocab') || p.classList.contains('lingo-vocab-due') || p.classList.contains('lingo-tap-active') || p.classList.contains('lingo-tts-active'))) {
          return NodeFilter.FILTER_REJECT;
        }
        return NodeFilter.FILTER_ACCEPT;
      }
    });
    var list = [];
    var n;
    while ((n = walker.nextNode())) list.push(n);
    return list;
  }

  function applyVocabHighlights(dueArray, learningArray, enabled, duePhrases, learningPhrases) {
    highlightTaskToken++;
    var myToken = highlightTaskToken;
    if (highlightRafId) {
      cancelAnimationFrame(highlightRafId);
      highlightRafId = 0;
    }

    clearVocabHighlightsOn(contentEl);
    window.__lingoHighlightEnabled = enabled;
    if (Array.isArray(dueArray)) {
      window.__lingoDueWords = new Set(dueArray);
    }
    if (Array.isArray(learningArray)) {
      window.__lingoLearningWords = new Set(learningArray);
    }
    if (Array.isArray(duePhrases)) {
      window.__lingoDuePhrases = duePhrases;
    }
    if (Array.isArray(learningPhrases)) {
      window.__lingoLearningPhrases = learningPhrases;
    }

    var dueSet = window.__lingoDueWords;
    var learnSet = window.__lingoLearningWords;
    var dPhrases = window.__lingoDuePhrases || [];
    var lPhrases = window.__lingoLearningPhrases || [];

    if (!enabled || (dueSet.size === 0 && learnSet.size === 0 && dPhrases.length === 0 && lPhrases.length === 0)) {
      syncUnderContent();
      return;
    }

    var duePhraseSet = new Set(dPhrases);
    var allPhrases = dPhrases.concat(lPhrases);
    var phraseRegex = null;
    if (allPhrases.length > 0) {
      var pat = allPhrases.map(function(p) {
        var esc = escapeRegExp(p).replace(/\s+/g, '\\s+');
        return CJK_KANA_RE.test(p) ? esc : ('\\b' + esc + '\\b');
      }).join('|');
      phraseRegex = new RegExp('(?:' + pat + ')', 'gi');
    }

    var nodes = collectTextNodes();

    // 1. Highlight saved multi-word / CJK compound phrases first (if any)
    if (phraseRegex) {
      for (var pi = 0; pi < nodes.length; pi++) {
        var pNode = nodes[pi];
        if (!pNode.parentNode) continue;
        var pText = pNode.nodeValue;
        phraseRegex.lastIndex = 0;
        var pm;
        var pLast = 0;
        var pFrag = null;
        while ((pm = phraseRegex.exec(pText)) !== null) {
          var matchedPhrase = pm[0];
          if (!matchedPhrase) break;
          var normP = matchedPhrase.toLowerCase().replace(/\s+/g, ' ');
          var pCls = duePhraseSet.has(normP) ? 'lingo-vocab-due' : 'lingo-vocab';
          if (!pFrag) pFrag = document.createDocumentFragment();
          if (pm.index > pLast) {
            pFrag.appendChild(document.createTextNode(pText.slice(pLast, pm.index)));
          }
          var pSpan = document.createElement('span');
          pSpan.className = pCls;
          pSpan.textContent = matchedPhrase;
          pFrag.appendChild(pSpan);
          pLast = pm.index + matchedPhrase.length;
        }
        if (pFrag) {
          if (pLast < pText.length) {
            pFrag.appendChild(document.createTextNode(pText.slice(pLast)));
          }
          pNode.parentNode.replaceChild(pFrag, pNode);
        }
      }
      nodes = collectTextNodes();
    }

    if (dueSet.size === 0 && learnSet.size === 0) {
      syncUnderContent();
      return;
    }

    // 2. Time-sliced single-word pass (4.5ms budget per slice -> guaranteed 120fps zero main-thread jank!)
    // Prioritize nodes around current page ratio first so visible page highlights appear on frame 0!
    var approxFocusIdx = totalPages <= 1 ? 0 : Math.floor((currentPage / Math.max(1, totalPages - 1)) * nodes.length);
    var orderedNodes = [];
    var lo = approxFocusIdx, hi = approxFocusIdx + 1;
    while (lo >= 0 || hi < nodes.length) {
      if (lo >= 0) orderedNodes.push(nodes[lo--]);
      if (hi < nodes.length) orderedNodes.push(nodes[hi++]);
    }

    var cursor = 0;
    var SLICE_BUDGET_MS = 4.5;

    function processHighlightSlice() {
      if (myToken !== highlightTaskToken) return;
      var t0 = performance.now();
      while (cursor < orderedNodes.length) {
        highlightSingleTextNode(orderedNodes[cursor], dueSet, learnSet);
        cursor++;
        if ((cursor & 7) === 0 && (performance.now() - t0) >= SLICE_BUDGET_MS) {
          break;
        }
      }
      if (cursor < orderedNodes.length) {
        highlightRafId = requestAnimationFrame(processHighlightSlice);
      } else {
        highlightRafId = 0;
        syncUnderContent();
      }
    }

    // Run first slice synchronously so the visible viewport highlights immediately
    processHighlightSlice();
  }
  window.applyVocabHighlights = applyVocabHighlights;

  // ---- Fanqie-Style Live Audiobook Sentence Highlighting & Auto Page-Turn Sync ----

  var lastTtsCharCursor = 0;

  function clearTtsHighlight() {
    clearTtsMidPageTimers();
    ttsSpokenStartPage = -1;
    ttsSpokenEndPage = -1;
    if (!contentEl) return;
    var active = contentEl.querySelectorAll('span.lingo-tts-active');
    for (var i = 0; i < active.length; i++) {
      unwrapSpan(active[i]);
    }
    syncUnderContent();
  }
  window.clearTtsHighlight = clearTtsHighlight;

  function buildReadableLinearIndex() {
    if (!contentEl) return { entries: [], fullNorm: '', nodeStart: new Map(), nodes: [] };
    var walker = document.createTreeWalker(contentEl, NodeFilter.SHOW_TEXT, {
      acceptNode: function(node) {
        if (!node.nodeValue) return NodeFilter.FILTER_REJECT;
        var p = node.parentNode;
        if (!p) return NodeFilter.FILTER_REJECT;
        var tag = p.tagName;
        if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'RT' || tag === 'RP') return NodeFilter.FILTER_REJECT;
        return NodeFilter.FILTER_ACCEPT;
      }
    });

    var entries = [];
    var normChars = [];
    var nodeStart = new Map();
    var nodes = [];
    var prevWasSpace = true;
    var tNode;
    while ((tNode = walker.nextNode())) {
      var raw = tNode.nodeValue;
      var recordedNode = false;
      for (var ci = 0; ci < raw.length; ci++) {
        var ch = raw.charAt(ci);
        var isSp = /\s/.test(ch);
        if (isSp) {
          if (!prevWasSpace) {
            if (!recordedNode) {
              nodeStart.set(tNode, entries.length);
              nodes.push(tNode);
              recordedNode = true;
            }
            entries.push({ node: tNode, idx: ci });
            normChars.push(' ');
            prevWasSpace = true;
          }
        } else {
          if (!recordedNode) {
            nodeStart.set(tNode, entries.length);
            nodes.push(tNode);
            recordedNode = true;
          }
          entries.push({ node: tNode, idx: ci });
          normChars.push(ch);
          prevWasSpace = false;
        }
      }
    }
    return {
      entries: entries,
      fullNorm: normChars.join(''),
      nodeStart: nodeStart,
      nodes: nodes
    };
  }

  function resolveCharOffset(index, textNode, rawIdx) {
    var start = index.nodeStart.get(textNode);
    if (start === undefined) return -1;
    var entries = index.entries;
    for (var i = start; i < entries.length && entries[i].node === textNode; i++) {
      if (entries[i].idx >= rawIdx) return i;
    }
    return start;
  }

  window.getCurrentPageStartAnchor = function() {
    var index = buildReadableLinearIndex();
    var total = index.fullNorm.length;
    if (!total || !contentEl) {
      return JSON.stringify({ charOffset: 0, totalChars: 0, snippet: '' });
    }
    var vh = Math.max(200, window.innerHeight);
    var probeXs = [
      Math.max(8, currentMarginPx + 6),
      Math.max(16, currentMarginPx + 24),
      Math.max(32, currentMarginPx + 52),
      Math.floor(pageWidth * 0.35)
    ];

    // Stage 1: Fast top-to-bottom caret hit-testing within the visible viewport
    var charRange = document.createRange();
    for (var py = 28; py <= vh - 68; py += 18) {
      for (var xi = 0; xi < probeXs.length; xi++) {
        var px = probeXs[xi];
        if (px >= pageWidth - 8) continue;
        var cr = getCaretRange(px, py);
        if (!cr || !cr.startContainer || cr.startContainer.nodeType !== 3) continue;
        var tn = cr.startContainer;
        if (!index.nodeStart.has(tn)) continue;
        var tLen = tn.nodeValue ? tn.nodeValue.length : 0;
        if (tLen <= 0) continue;
        var off = Math.min(Math.max(0, cr.startOffset), tLen - 1);
        try {
          charRange.setStart(tn, off);
          charRange.setEnd(tn, Math.min(tLen, off + 1));
          var rect = charRange.getBoundingClientRect();
          if (rect.width > 0 && rect.left >= -2 && rect.left < pageWidth - 4 && rect.top >= 14 && rect.bottom <= vh - 36) {
            var co = resolveCharOffset(index, tn, off);
            if (co >= 0) {
              var snip = index.fullNorm.slice(co, co + 64).trim();
              if (snip.length >= 2) {
                return JSON.stringify({ charOffset: co, totalChars: total, snippet: snip });
              }
            }
          }
        } catch (err) {}
      }
    }

    // Stage 2: Exact character-level rect scan across text nodes intersecting visible page [0, pageWidth]
    var nodeRange = document.createRange();
    for (var ni = 0; ni < index.nodes.length; ni++) {
      var cand = index.nodes[ni];
      var txt = cand.nodeValue || '';
      if (!txt.trim()) continue;
      try {
        nodeRange.selectNodeContents(cand);
        var nr = nodeRange.getBoundingClientRect();
        if (nr.right <= 2 || nr.left >= pageWidth - 4 || nr.bottom <= 14) continue;
        for (var ci = 0; ci < txt.length; ci++) {
          if (/\s/.test(txt.charAt(ci))) continue;
          charRange.setStart(cand, ci);
          charRange.setEnd(cand, ci + 1);
          var crRect = charRange.getBoundingClientRect();
          if (crRect.width > 0 && crRect.left >= -2 && crRect.left < pageWidth - 4 && crRect.top >= 14 && crRect.bottom <= vh - 36) {
            var co2 = resolveCharOffset(index, cand, ci);
            if (co2 >= 0) {
              var snip2 = index.fullNorm.slice(co2, co2 + 64).trim();
              if (snip2.length >= 2) {
                return JSON.stringify({ charOffset: co2, totalChars: total, snippet: snip2 });
              }
            }
          }
        }
      } catch (err2) {}
    }

    return JSON.stringify({ charOffset: 0, totalChars: total, snippet: '' });
  };

  window.getFirstVisibleTextSnippet = function() {
    try {
      return JSON.parse(window.getCurrentPageStartAnchor()).snippet || '';
    } catch (e) {
      return '';
    }
  };

  function findBestMatch(haystack, sub, expPos, seqStart) {
    if (!sub || !haystack) return -1;
    if (seqStart >= 0) {
      var seqHit = haystack.indexOf(sub, seqStart);
      if (seqHit >= 0 && seqHit <= seqStart + 800) {
        return seqHit;
      }
    }
    var bestIdx = -1;
    var bestDist = 1e12;
    var from = 0;
    while (from <= haystack.length - sub.length) {
      var idx = haystack.indexOf(sub, from);
      if (idx < 0) break;
      var dist = Math.abs(idx - expPos);
      if (dist < bestDist) {
        bestDist = dist;
        bestIdx = idx;
      }
      from = idx + Math.max(1, sub.length);
    }
    return bestIdx;
  }

  function inspectActiveTtsPages(spans) {
    if (!spans || !spans.length || !contentEl) {
      return { pages: [], minPage: -1, maxPage: -1, pageWidths: {}, totalW: 0 };
    }
    var cRect = contentEl.getBoundingClientRect();
    var pageWidths = {};
    var totalW = 0;
    for (var si = 0; si < spans.length; si++) {
      var rects = spans[si].getClientRects();
      for (var ri = 0; ri < rects.length; ri++) {
        var r = rects[ri];
        if (r.width <= 0.5 || r.height <= 0.5) continue;
        var sampleX = r.left + Math.min(8, r.width * 0.5);
        var relX = sampleX - cRect.left;
        if (relX < -4) continue;
        var p = Math.max(0, Math.min(totalPages - 1, Math.floor((relX + 6) / pageWidth)));
        pageWidths[p] = (pageWidths[p] || 0) + r.width;
        totalW += r.width;
      }
    }
    var pages = Object.keys(pageWidths).map(function(k) { return Number(k); }).sort(function(a, b) { return a - b; });
    if (!pages.length) {
      return { pages: [], minPage: -1, maxPage: -1, pageWidths: {}, totalW: 0 };
    }
    return {
      pages: pages,
      minPage: pages[0],
      maxPage: pages[pages.length - 1],
      pageWidths: pageWidths,
      totalW: totalW
    };
  }

  function repositionToActiveTtsSpan(animated) {
    if (!contentEl) return;
    var spans = contentEl.querySelectorAll('span.lingo-tts-active');
    if (!spans || !spans.length) return;
    var info = inspectActiveTtsPages(spans);
    if (info.minPage < 0) return;
    ttsSpokenStartPage = info.minPage;
    ttsSpokenEndPage = info.maxPage;
    var targetPage = info.minPage;
    if (info.maxPage > info.minPage && info.totalW > 0) {
      var startShare = (info.pageWidths[info.minPage] || 0) / info.totalW;
      if (startShare < 0.28) {
        targetPage = info.pages[1];
      }
    }
    if (targetPage !== currentPage && !isDraggingPage) {
      goToPage(targetPage, !!animated, false);
    }
  }

  window.highlightTtsSentence = function(sentenceText, sentenceIndex, totalSentences, speed) {
    ttsHighlightToken++;
    var myToken = ttsHighlightToken;
    clearTtsHighlight();
    var needle = (sentenceText || '').replace(/\s+/g, ' ').trim();
    if (!needle || !contentEl) return;
    if (sentenceIndex === 0) {
      lastTtsCharCursor = 0;
      lastTtsSentenceIndex = -1;
    }

    var index = buildReadableLinearIndex();
    var entries = index.entries;
    var fullNorm = index.fullNorm;
    if (!fullNorm.length) return;

    var hasIdx = (typeof sentenceIndex === 'number' && sentenceIndex >= 0);
    var expectedPos = (totalSentences && totalSentences > 1 && hasIdx)
      ? Math.round((sentenceIndex / totalSentences) * fullNorm.length)
      : lastTtsCharCursor;
    var seqStart = (hasIdx && sentenceIndex === lastTtsSentenceIndex + 1)
      ? Math.max(0, lastTtsCharCursor - 24)
      : -1;

    var hitStart = -1;
    var hitEnd = -1;
    var probe = needle.length > 36 ? needle.slice(0, 36) : needle;
    hitStart = findBestMatch(fullNorm, probe, expectedPos, seqStart);
    if (hitStart < 0 && probe.length > 14) {
      hitStart = findBestMatch(fullNorm, probe.slice(0, 14), expectedPos, seqStart);
    }
    if (hitStart >= 0) {
      hitEnd = Math.min(entries.length, hitStart + needle.length);
    } else {
      // Compact fallback: ignore spaces, wrappers, and invisible soft breaks when matching HTML vs extracted text
      var STRIP_RE = /[\s"'“”‘’「」『』《》【】（）()\[\]\u200B\uFEFF\u00AD]/g;
      var compactChars = [];
      var compactToEntryIdx = [];
      for (var fi = 0; fi < fullNorm.length; fi++) {
        var fch = fullNorm.charAt(fi);
        if (!/[\s"'“”‘’「」『』《》【】（）()\[\]\u200B\uFEFF\u00AD]/.test(fch)) {
          compactChars.push(fch);
          compactToEntryIdx.push(fi);
        }
      }
      var compactFull = compactChars.join('');
      var cNeedle = needle.replace(STRIP_RE, '');
      if (compactFull.length > 0 && cNeedle.length > 0) {
        var expCompact = (totalSentences && totalSentences > 1 && hasIdx)
          ? Math.round((sentenceIndex / totalSentences) * compactFull.length)
          : Math.round((lastTtsCharCursor / Math.max(1, fullNorm.length)) * compactFull.length);
        var cSeqStart = (hasIdx && sentenceIndex === lastTtsSentenceIndex + 1)
          ? Math.max(0, Math.round((Math.max(0, lastTtsCharCursor - 24) / Math.max(1, fullNorm.length)) * compactFull.length))
          : -1;
        var cProbes = [];
        if (cNeedle.length > 24) cProbes.push(cNeedle.slice(0, 24));
        else cProbes.push(cNeedle);
        if (cNeedle.length > 10) cProbes.push(cNeedle.slice(0, 10));
        if (cNeedle.length > 5) cProbes.push(cNeedle.slice(0, 5));
        var cStart = -1;
        for (var pi = 0; pi < cProbes.length; pi++) {
          cStart = findBestMatch(compactFull, cProbes[pi], expCompact, cSeqStart);
          if (cStart >= 0) break;
        }
        if (cStart >= 0) {
          var cEndIdx = Math.min(compactFull.length - 1, cStart + cNeedle.length - 1);
          hitStart = compactToEntryIdx[cStart];
          hitEnd = Math.min(entries.length, compactToEntryIdx[cEndIdx] + 1);
        }
      }
    }

    if (hitStart < 0 || hitEnd <= hitStart) return;

    while (hitEnd > hitStart + 1 && fullNorm.charAt(hitEnd - 1) === ' ') hitEnd--;
    lastTtsCharCursor = hitEnd;
    lastTtsSentenceIndex = hasIdx ? sentenceIndex : -1;

    // Group contiguous character spans per text node and wrap safely in reverse order
    var slices = [];
    var curNode = null;
    var sStart = 0;
    var sEnd = 0;
    for (var k = hitStart; k < hitEnd; k++) {
      var ent = entries[k];
      if (ent.node !== curNode) {
        if (curNode) slices.push({ node: curNode, start: sStart, end: sEnd });
        curNode = ent.node;
        sStart = ent.idx;
        sEnd = ent.idx + 1;
      } else {
        sEnd = ent.idx + 1;
      }
    }
    if (curNode) slices.push({ node: curNode, start: sStart, end: sEnd });

    var createdSpans = [];
    for (var si = slices.length - 1; si >= 0; si--) {
      var sl = slices[si];
      var txt = sl.node.nodeValue || '';
      var parent = sl.node.parentNode;
      if (!parent || sl.start >= txt.length) continue;
      var clampedEnd = Math.min(txt.length, sl.end);
      var frag = document.createDocumentFragment();
      if (sl.start > 0) {
        frag.appendChild(document.createTextNode(txt.slice(0, sl.start)));
      }
      var sp = document.createElement('span');
      sp.className = 'lingo-tts-active';
      sp.textContent = txt.slice(sl.start, clampedEnd);
      frag.appendChild(sp);
      createdSpans.push(sp);
      if (clampedEnd < txt.length) {
        frag.appendChild(document.createTextNode(txt.slice(clampedEnd)));
      }
      parent.replaceChild(frag, sl.node);
    }
    createdSpans.reverse();
    syncUnderContent();

    var info = inspectActiveTtsPages(createdSpans);
    if (info.minPage < 0) return;
    ttsSpokenStartPage = info.minPage;
    ttsSpokenEndPage = info.maxPage;

    // Free-browse guard: if user flipped away, never yank the viewport back
    if (!ttsFollowActive) {
      if (currentPage >= info.minPage && currentPage <= info.maxPage) {
        setTtsFollowInternal(true);
      } else {
        return;
      }
    }

    pageExplicitlyPositioned = true;
    if (info.minPage === info.maxPage) {
      if (currentPage !== info.minPage && !isDraggingPage) {
        goToPage(info.minPage, true, false);
      }
      return;
    }

    // Sentence spans 2 or more horizontal pages: stay/jump cleanly and schedule mid-sentence page turn!
    var startShare = info.totalW > 0 ? ((info.pageWidths[info.minPage] || 0) / info.totalW) : 1;
    if (currentPage === info.maxPage) {
      return;
    }
    if (startShare < 0.28) {
      var jumpPage = info.pages[1];
      if (currentPage !== jumpPage && !isDraggingPage) {
        goToPage(jumpPage, true, false);
      }
      return;
    }

    if (currentPage !== info.minPage && !isDraggingPage) {
      goToPage(info.minPage, true, false);
    }

    var cjkMatches = needle.match(/[\u3400-\u9FFF\u3040-\u30FF\uAC00-\uD7AF]/g);
    var cjkN = cjkMatches ? cjkMatches.length : 0;
    var otherN = Math.max(0, needle.length - cjkN);
    var effSpeed = Math.max(0.5, Math.min(2.5, Number(speed) || 1.0));
    var estMs = ((cjkN / 4.6) + (otherN / 14.5)) * 1000 / effSpeed;

    var cumW = info.pageWidths[info.minPage] || 0;
    for (var pIdx = 1; pIdx < info.pages.length; pIdx++) {
      var targetNextPage = info.pages[pIdx];
      var cumShare = info.totalW > 0 ? (cumW / info.totalW) : 0.5;
      var delayMs = Math.max(300, Math.min(Math.max(380, Math.round(estMs - 200)), Math.round(estMs * cumShare * 0.88)));
      (function(nextP, dMs) {
        var tid = setTimeout(function() {
          if (myToken !== ttsHighlightToken || !ttsFollowActive || isDraggingPage) return;
          if (currentPage !== nextP) {
            goToPage(nextP, true, false);
          }
        }, dMs);
        ttsMidPageTimers.push(tid);
      })(targetNextPage, delayMs);
      cumW += (info.pageWidths[targetNextPage] || 0);
    }
  };

  // ---- Initial Layout & Resize / Image Load Re-pagination ----

  var initRatio = $initialPageRatio;

  function initPagination() {
    if (window.__lingoHighlightEnabled && (window.__lingoDueWords.size > 0 || window.__lingoLearningWords.size > 0 || window.__lingoDuePhrases.length > 0 || window.__lingoLearningPhrases.length > 0)) {
      applyVocabHighlights(Array.from(window.__lingoDueWords), Array.from(window.__lingoLearningWords), true, window.__lingoDuePhrases, window.__lingoLearningPhrases);
    } else {
      syncUnderContent();
    }
    relayoutPages(initRatio);
    setTimeout(function() {
      if (!pageExplicitlyPositioned) {
        relayoutPages(initRatio);
      } else {
        relayoutPages();
        if (ttsFollowActive && ttsSpokenStartPage >= 0 && !isDraggingPage) {
          repositionToActiveTtsSpan(false);
        }
      }
    }, 180);
  }

  window.addEventListener('DOMContentLoaded', initPagination);
  window.addEventListener('load', function() {
    var imgs = contentEl.querySelectorAll('img');
    if (imgs.length > 0) {
      syncUnderContent();
      relayoutPages(initRatio);
    }
  });
  window.addEventListener('resize', function() {
    relayoutPages();
  });
})();
</script>
</body>
</html>
        """.trimIndent()
    }
}
