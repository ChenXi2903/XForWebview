/*
 * XFW overlay guard: injected into the overlay WebView (login / full web mode / web-reuse tabs).
 * When the native side says guard is active (web-reuse tab), clicks on X's own bottom-bar
 * Home / Search entries are intercepted and mapped to the matching native Home / Search tab.
 */
(function () {
  try {
    if (window.top && window.top !== window.self) return;
    var host = (location.hostname || '').toLowerCase();
    if (!(host === 'x.com' || host.endsWith('.x.com') || host === 'twitter.com' || host.endsWith('.twitter.com'))) return;
    if (window.__XFW_OVERLAY_GUARD__) return;
    window.__XFW_OVERLAY_GUARD__ = true;
  } catch (e) { return; }

  function findTab(el) {
    var node = el;
    var depth = 0;
    while (node && node !== document && depth < 12) {
      if (node.getAttribute) {
        var tid = node.getAttribute('data-testid') || '';
        if (tid === 'AppTabBar_Home_Link') return { kind: 'home', href: node.getAttribute('href') || '' };
        if (tid === 'AppTabBar_Explore_Link' || tid === 'AppTabBar_Search_Link') return { kind: 'search', href: node.getAttribute('href') || '' };
      }
      node = node.parentElement;
      depth++;
    }
    var a = el && el.closest ? el.closest('a[href]') : null;
    if (a) {
      var href = a.getAttribute('href') || '';
      var nav = a.closest ? a.closest('nav, [role="navigation"]') : null;
      if (nav) {
        if (/^(https:\/\/(x|twitter)\.com)?\/home(\/|$|\?)/.test(href)) return { kind: 'home', href: href };
        if (/^(https:\/\/(x|twitter)\.com)?\/(explore|search)(\/|$|\?)/.test(href)) return { kind: 'search', href: href };
      }
    }
    return null;
  }

  document.addEventListener('click', function (ev) {
    try {
      var hit = findTab(ev.target);
      if (!hit) return;
      if (!(window.XFWOverlay && typeof window.XFWOverlay.onTabClick === 'function')) return;
      var handled = false;
      try { handled = !!window.XFWOverlay.onTabClick(String(hit.kind), String(hit.href)); } catch (e) {}
      if (handled) {
        ev.preventDefault();
        ev.stopPropagation();
        if (ev.stopImmediatePropagation) ev.stopImmediatePropagation();
      }
    } catch (e) {}
  }, true);
})();
