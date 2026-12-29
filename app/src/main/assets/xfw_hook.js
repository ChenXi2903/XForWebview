/*
 * XFW Engine Hook
 * Injected at document start into x.com pages running inside the background WebView.
 * Responsibilities:
 *   1. Observe fetch/XHR GraphQL traffic (URL, headers, body) and remember query ids + features.
 *   2. Normalize tweet objects from GraphQL responses into a compact JSON structure for native UI.
 *   3. Expose window.XFW for native-triggered calls: refresh home, load more, search,
 *      tweet detail, like/retweet/bookmark/reply/compose.
 * This script never alters the page's own behavior; it only observes and forwards data.
 */
(function () {
  'use strict';
  if (window.top && window.top !== window.self) return;
  if (window.__XFW_HOOKED__) return;
  window.__XFW_HOOKED__ = true;

  // The background WebView is a headless data engine: never let x.com play audio/video here.
  (function killEngineMedia() {
    function stopEl(el) {
      if (!el) return;
      try { el.muted = true; } catch (e) {}
      try { el.volume = 0; } catch (e) {}
      try { el.pause(); } catch (e) {}
    }
    function sweep() {
      try {
        if (!document.querySelectorAll) return;
        var list = document.querySelectorAll('video,audio');
        for (var i = 0; i < list.length; i++) stopEl(list[i]);
      } catch (e) {}
    }
    try {
      if (!document.addEventListener) return;
      document.addEventListener('play', function (ev) { stopEl(ev && ev.target); }, true);
      document.addEventListener('playing', function (ev) { stopEl(ev && ev.target); }, true);
      // Do NOT use a subtree MutationObserver here: x.com mutates DOM constantly and
      // querySelectorAll on every mutation blocks the React app (breaks startup refresh).
      try { setInterval(sweep, 3000); } catch (e) {}
      if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', sweep);
      else sweep();
    } catch (e) {}
  })();

  var B = window.XFWAndroid || null;
  var INIT = window.__XFW_INIT__ || (window.__XFW_INIT__ = {});
  // Preferred path: WebMessageListener proxy (main frame, trusted origin checked in native code).
  // Fallback to legacy JavascriptInterface only when the proxy is unavailable (e.g. unit tests).
  function sendNative(name, args) {
    try {
      if (window.XFWMessages && typeof window.XFWMessages.postMessage === 'function') {
        window.XFWMessages.postMessage(JSON.stringify({ name: name, args: args || [] }));
        return;
      }
      if (B && typeof B[name] === 'function') B[name].apply(B, args || []);
    } catch (e) {}
  }
  function b1(name, a) {
    sendNative(name, [String(a === undefined ? '' : a)]);
  }
  function b2(name, a, b) {
    sendNative(name, [String(a === undefined ? '' : a), String(b === undefined ? '' : b)]);
  }
  function b3(name, a, b, c) {
    sendNative(name, [String(a === undefined ? '' : a), String(b === undefined ? '' : b), String(c === undefined ? '' : c)]);
  }
  function log(msg) { b1('log', '[hook] ' + msg); }

  var META = window.__XFW_META__ = window.__XFW_META__ || {
    ops: {},          // operationName -> { qid }
    features: null,   // last seen GraphQL features object
    fieldToggles: null,
    opFeatures: {},   // operationName -> features object seen with that op
    opFieldToggles: {},
    headers: {},      // last seen GraphQL headers (lowercase keys)
    templates: {},    // operationName -> { variables, features, fieldToggles }
    loggedTpl: {},
    flags: {},        // operationName -> { append: bool } (one-shot, set by our own requests)
    cursors: {},      // homeBottom, userBottom, searchBottom etc.
    lastHomeAt: 0,
    lastHomeOp: '',
    selfProfile: null
  };
  var QUERIES = window.__XFW_QUERIES__ = window.__XFW_QUERIES__ || {};
  (function initQueriesFromNative() {
    try {
      var pre = INIT && INIT.queries;
      if (pre && typeof pre === 'object') {
        for (var k0 in pre) { if (pre[k0]) QUERIES[k0] = String(pre[k0]); }
        return;
      }
      if (B && typeof B.getQueriesJson === 'function') {
        var raw = B.getQueriesJson();
        if (raw) {
          var obj = JSON.parse(String(raw));
          for (var k in obj) { if (obj[k]) QUERIES[k] = obj[k]; }
        }
      }
    } catch (e) {}
  })();

  // ---------- GraphQL request observation ----------

  function parseGraphQL(url) {
    var m = String(url || '').match(/\/graphql\/([^\/?#]+)\/([^\/?#]+)/);
    if (!m) return null;
    return { qid: m[1], op: decodeURIComponent(m[2].split('?')[0]) };
  }

  var KEEP_HEADERS = [
    'authorization', 'x-csrf-token', 'x-twitter-auth-type', 'x-twitter-active-user',
    'x-twitter-client-language', 'content-type', 'x-client-transaction-id',
    'x-twitter-web-user-context', 'x-async-screen-name', 'x-twitter-client-locale'
  ];

  function decodeQueryParam(qs, name) {
    try {
      var parts = qs.split('&');
      for (var i = 0; i < parts.length; i++) {
        var kv = parts[i].split('=');
        if (kv[0] === name && kv.length > 1) {
          var raw = kv.slice(1).join('=').replace(/\+/g, ' ');
          return JSON.parse(decodeURIComponent(raw));
        }
      }
    } catch (e) {}
    return null;
  }

  // Parses a GraphQL request body (or URL query params) and remembers variables/features/fieldToggles.
  function applyBody(rec, bodyStr) {
    if (!bodyStr || typeof bodyStr !== 'string') return;
    var body;
    try { body = JSON.parse(bodyStr); } catch (e) { return; }
    if (!body || typeof body !== 'object') return;
    var op = (rec && rec.op) ? rec.op : '';
    var feats = (body.features && typeof body.features === 'object') ? body.features : null;
    var toggles = (body.fieldToggles && typeof body.fieldToggles === 'object') ? body.fieldToggles : null;
    if (feats) {
      META.features = feats;
      if (op) META.opFeatures[op] = feats;
    }
    if (toggles) {
      META.fieldToggles = toggles;
      if (op) META.opFieldToggles[op] = toggles;
    }
    if (body.variables && typeof body.variables === 'object') {
      var v = body.variables;
      if (op) {
        // Only remember templates captured from the real page traffic. Requests issued by the
        // native layer (refresh/load-more/detail) must not overwrite them with synthetic vars.
        if (!META._inNativeFetch) {
          META.templates[op] = { variables: v, features: feats, fieldToggles: toggles };
        }
        if (!META.loggedTpl[op]) {
          META.loggedTpl[op] = 1;
          log('template captured: ' + op + ' (features=' + (feats ? Object.keys(feats).length : 0) + ', vars=' + Object.keys(v).join(',') + ')');
        }
      }
      if (rec) {
        if (v.focalTweetId) rec.focalId = String(v.focalTweetId);
        if (v.rawQuery) rec.rawQuery = String(v.rawQuery);
        if (v.product) rec.product = String(v.product);
        if (v.screen_name) rec.screenName = String(v.screen_name);
        if (v.userId) rec.userId = String(v.userId);
        if (v.user_id) rec.targetUserId = String(v.user_id);
        if (v.tweet_id && !rec.focalId) rec.focalId = String(v.tweet_id);
      }
    }
  }

  function recordRequest(url, method, headersObj, bodyStr) {
    var g = parseGraphQL(url);
    if (!g) return null;
    var rec = { op: g.op, qid: g.qid, focalId: '', rawQuery: '', product: '', append: false, tag: '', method: method || 'GET' };
    META.ops[g.op] = { qid: g.qid };
    var keep = {};
    for (var i = 0; i < KEEP_HEADERS.length; i++) {
      var k = KEEP_HEADERS[i];
      if (headersObj && headersObj[k]) keep[k] = headersObj[k];
    }
    if (Object.keys(keep).length > 0) {
      for (var hk in keep) META.headers[hk] = keep[hk];
    }
    if (bodyStr) {
      applyBody(rec, bodyStr);
    } else {
      // Some requests carry variables/features as URL query parameters (GET style).
      var sUrl = String(url || '');
      var qi = sUrl.indexOf('?');
      if (qi >= 0) {
        var qs = sUrl.slice(qi + 1).split('#')[0];
        var qv = decodeQueryParam(qs, 'variables');
        var qf = decodeQueryParam(qs, 'features');
        var qt = decodeQueryParam(qs, 'fieldToggles');
        if (qv || qf || qt) {
          applyBody(rec, JSON.stringify({ variables: qv || undefined, features: qf || undefined, fieldToggles: qt || undefined }));
        }
      }
    }
    if ((g.op === 'HomeTimeline' || g.op === 'HomeLatestTimeline') && !META._inNativeFetch) {
      META.lastHomeOp = g.op;
    }
    var flag = META.flags[g.op];
    if (flag) { rec.append = !!flag.append; rec.tag = flag.tag || ''; delete META.flags[g.op]; }
    b3('onGraphQLMeta', g.op, g.qid, '{}');
    return rec;
  }

  // ---------- Tweet normalization ----------

  function unwrapTweet(r) {
    if (!r || typeof r !== 'object') return null;
    if (r.__typename === 'TweetWithVisibilityResults' && r.tweet) return r.tweet;
    if (r.legacy && r.rest_id) return r;
    return null;
  }

  function parseVideoDims(u) {
    var re = /(?:^|[^0-9])(\d{3,4})\s*[xX\u00d7]\s*(\d{3,4})(?:$|[^0-9])/;
    var mm = String(u || '').match(re);
    if (!mm) return null;
    var w = parseInt(mm[1], 10);
    var h = parseInt(mm[2], 10);
    if (w < 144 || h < 144 || w > 8000 || h > 8000) return null;
    return { w: w, h: h };
  }

  function qualityLabel(u, br, dims) {
    var d = dims || parseVideoDims(u);
    if (d) {
      // Use the short side so portrait clips (e.g. 720x1280) are labelled 720p, not 1280p.
      var shortSide = Math.min(d.w, d.h);
      if (shortSide > 0) return shortSide + 'p';
    }
    if (br) return Math.round(br / 1000) + 'k';
    return '默认';
  }

  function pickMedia(legacy) {
    var arr = (legacy.extended_entities && legacy.extended_entities.media) ||
              (legacy.entities && legacy.entities.media) || [];
    var out = [];
    for (var i = 0; i < arr.length; i++) {
      var m = arr[i] || {};
      var type = m.type === 'photo' ? 'photo' : (m.type === 'animated_gif' ? 'gif' : 'video');
      var videoUrl = '';
      var variantsOut = [];
      if (type !== 'photo' && m.video_info && m.video_info.variants) {
        var mp4s = [];
        for (var j = 0; j < m.video_info.variants.length; j++) {
          var v = m.video_info.variants[j] || {};
          if (v.content_type === 'video/mp4' && v.url) {
            mp4s.push({ url: String(v.url), bitrate: v.bitrate || 0 });
          }
        }
        mp4s.sort(function (a, b) { return (b.bitrate || 0) - (a.bitrate || 0); });
        var seenLabel = {};
        for (var k = 0; k < mp4s.length; k++) {
          var item = mp4s[k];
          var dims = parseVideoDims(item.url);
          var label = qualityLabel(item.url, item.bitrate, dims);
          if (seenLabel[label]) continue;
          seenLabel[label] = 1;
          variantsOut.push({
            url: item.url,
            label: label,
            bitrate: item.bitrate,
            width: dims ? dims.w : 0,
            height: dims ? dims.h : 0
          });
        }
        if (variantsOut.length > 0) videoUrl = variantsOut[0].url;
      }
      if (type === 'gif' && !videoUrl) {
        // Some payloads omit video_info for animated GIFs; use the direct mp4 URL if available,
        // otherwise expose the still cover instead of failing video parsing later.
        var direct = m.media_url_https || m.media_url || '';
        if (/\.mp4(\?|$)/i.test(direct)) {
          videoUrl = direct;
          variantsOut.push({ url: direct, label: 'GIF', bitrate: 0 });
        }
      }
      var url = m.media_url_https || m.media_url || '';
      out.push({ type: type, url: url, thumb: url, videoUrl: videoUrl, variants: variantsOut });
    }
    return out;
  }

  function convertTweet(t, entryId, rtDepth) {
    try {
      var legacy = t.legacy || {};
      var ur = (t.core && t.core.user_results && t.core.user_results.result) ||
               (t.user_results && t.user_results.result) || null;
      if (ur && ur.__typename === 'UserWithVisibilityResults' && ur.user) ur = ur.user;
      var ul = (ur && ur.legacy) || {};
      var uc = (ur && ur.core) || {};
      var uav = (ur && ur.avatar && typeof ur.avatar === 'object') ? ur.avatar : {};
      var outerScreenName = uc.screen_name || ul.screen_name || (ur && ur.screen_name) || '';
      var outerName = uc.name || ul.name || (ur && ur.name) || '';
      // Retweets often arrive with a different wrapper id. Canonicalize to the original tweet
      // (its id + author + media) and only remember who reposted it, so the same original post
      // cannot appear twice under two different retweet ids.
      if (!rtDepth) {
        var rtRes = (legacy.retweeted_status_result && legacy.retweeted_status_result.result) ||
                    (t.retweeted_status_result && t.retweeted_status_result.result) || null;
        var rtRaw = rtRes ? unwrapTweet(rtRes) : null;
        if (rtRaw && !(rtRaw.legacy && rtRaw.legacy.retweeted_status_result) && !rtRaw.retweeted_status_result) {
          var rtDto = convertTweet(rtRaw, entryId, 1);
          if (rtDto) {
            if (!rtDto.retweetedBy) rtDto.retweetedBy = outerScreenName;
            if (!rtDto.retweetedByName) rtDto.retweetedByName = outerName;
            return rtDto;
          }
        }
      }
      var text = legacy.full_text || '';
      var noteRes = t.note_tweet && t.note_tweet.note_tweet_results && t.note_tweet.note_tweet_results.result;
      if (noteRes && noteRes.text) text = noteRes.text;
      var quoted = null;
      if (t.quoted_status_result && t.quoted_status_result.result) {
        var qt = unwrapTweet(t.quoted_status_result.result);
        if (qt) quoted = convertTweet(qt, '');
      }
      var rawAvatar = String(uav.image_url || ul.profile_image_url_https || ul.profile_image_url || (ur && ur.profile_image_url_https) || '');
      var screenName = uc.screen_name || ul.screen_name || (ur && ur.screen_name) || '';
      var userName = uc.name || ul.name || (ur && ur.name) || '';
      if (!screenName && Array.isArray(t.user_results)) { /* keep empty */ }
      var avatar = rawAvatar ? rawAvatar.replace('_normal.', '_x96.') : '';
      return {
        id: String(t.rest_id),
        text: String(text),
        createdAt: legacy.created_at || '',
        lang: legacy.lang || '',
        userId: ur && ur.rest_id ? String(ur.rest_id) : '',
        screenName: screenName,
        name: userName,
        avatar: avatar,
        verified: !!(ur && (ur.is_blue_verified || ul.verified || (ur.verification && ur.verification.verified))),
        media: pickMedia(legacy),
        likeCount: legacy.favorite_count || t.favorite_count || 0,
        retweetCount: legacy.retweet_count || t.retweet_count || 0,
        replyCount: legacy.reply_count || t.reply_count || t.conversation_count || 0,
        bookmarkCount: legacy.bookmark_count || t.bookmark_count || 0,
        favorited: !!legacy.favorited,
        retweeted: !!legacy.retweeted,
        bookmarked: !!legacy.bookmarked,
        inReplyToScreenName: legacy.in_reply_to_screen_name || '',
        inReplyToTweetId: legacy.in_reply_to_status_id_str || '',
        conversationId: legacy.conversation_id_str || '',
        entryId: entryId || '',
        retweetedBy: '',
        retweetedByName: '',
        quoted: quoted
      };
    } catch (e) {
      return null;
    }
  }

  function convertUser(u, entryId) {
    try {
      if (!u) return null;
      if (u.__typename === 'UserWithVisibilityResults' && u.user) u = u.user;
      if (!u || !u.rest_id) return null;
      var legacy = u.legacy || {};
      var core = u.core || {};
      var bioObj = u.profile_bio || {};
      var avatar = (u.avatar && typeof u.avatar === 'object' ? u.avatar.image_url : '') ||
                   legacy.profile_image_url_https || u.profile_image_url_https || '';
      if (avatar) avatar = String(avatar).replace('_normal.', '_x96.');
      var banner = String(legacy.profile_banner_url || u.profile_banner_url || '');
      if (banner && !/\/\d+x\d+$/.test(banner) && banner.indexOf('profile_banners') >= 0) banner += '/1500x500';
      var entRoot = (legacy.entities && legacy.entities.url && legacy.entities.url.urls) ||
                    (u.entities && u.entities.url && u.entities.url.urls) ||
                    (bioObj.entities && bioObj.entities.url && bioObj.entities.url.urls) || [];
      var website = '';
      try { if (entRoot.length) website = entRoot[0].expanded_url || entRoot[0].url || ''; } catch (e) {}
      if (!website) website = legacy.url || u.url || '';
      var rel = u.relationship_perspectives || {};
      var following = !!(rel.following || legacy.following || u.following);
      var locObj = u.location;
      var locText = legacy.location || (locObj && typeof locObj === 'object' ? (locObj.location || '') : (locObj || ''));
      var bioText = legacy.description || bioObj.description || u.description || '';
      return {
        id: String(u.rest_id),
        text: String(bioText),
        bio: String(bioText),
        createdAt: core.created_at || legacy.created_at || u.created_at || '',
        lang: legacy.lang || u.lang || '',
        screenName: core.screen_name || legacy.screen_name || u.screen_name || '',
        name: core.name || legacy.name || u.name || '',
        avatar: avatar,
        banner: banner,
        location: String(locText || ''),
        website: String(website || ''),
        followersCount: Number(legacy.followers_count != null ? legacy.followers_count
          : (u.followers_count != null ? u.followers_count : (legacy.normal_followers_count || 0))) || 0,
        followingCount: Number(legacy.friends_count != null ? legacy.friends_count
          : (u.friends_count != null ? u.friends_count : 0)) || 0,
        tweetCount: Number(legacy.statuses_count != null ? legacy.statuses_count
          : (u.statuses_count != null ? u.statuses_count : 0)) || 0,
        following: following,
        canDm: !!(legacy.can_dm || u.can_dm),
        verified: !!(u.is_blue_verified || legacy.verified || (u.verification && u.verification.verified)),
        media: [],
        quoted: null,
        isUser: true
      };
    } catch (e) { return null; }
  }

  // Extracts the primary user object from UserByScreenName / UserTweets / UserOriginalsTimeline / Viewer responses.
  function extractProfile(root) {
    var found = null;
    var seen = [];
    function isUserNode(node) {
      if (!node || typeof node !== 'object' || !node.rest_id) return false;
      var tn = node.__typename ? String(node.__typename) : '';
      if (tn && tn.indexOf('User') !== 0) return false;
      var sn = (node.core && node.core.screen_name) || (node.legacy && node.legacy.screen_name) || node.screen_name;
      return !!sn;
    }
    function visit(node, depth) {
      if (found || !node || typeof node !== 'object' || depth > 14) return;
      if (seen.length > 4000) return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) visit(node[i], depth + 1);
        return;
      }
      if (seen.indexOf(node) >= 0) return;
      seen.push(node);
      if (isUserNode(node)) {
        var dto = convertUser(node, '');
        if (dto && dto.screenName) { found = dto; return; }
      }
      var keys = ['data', 'user', 'result', 'user_results', 'viewer', 'profile', 'users', 'user_results_by_rest_id'];
      for (var k = 0; k < keys.length; k++) {
        if (!(keys[k] in node)) continue;
        var v = node[keys[k]];
        if (v && typeof v === 'object') visit(v, depth + 1);
        if (found) return;
      }
      for (var kk in node) {
        if (keys.indexOf(kk) >= 0) continue;
        var vv = node[kk];
        if (vv && typeof vv === 'object') visit(vv, depth + 1);
        if (found) return;
      }
    }
    visit(root, 0);
    return found;
  }

  function extractUsers(root) {
    var out = [];
    var seen = {};
    function visit(node) {
      if (!node || typeof node !== 'object') return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) visit(node[i]);
        return;
      }
      if (!node.tweet_results && node.user_results && node.user_results.result) {
        var dto = convertUser(node.user_results.result, '');
        if (dto && !seen[dto.id]) { seen[dto.id] = 1; out.push(dto); }
      }
      for (var k in node) {
        if (k === 'tweet_results' || k === 'user_results') continue;
        var v = node[k];
        if (v && typeof v === 'object') visit(v);
      }
    }
    visit(root);
    return out;
  }

  function extractTweets(root) {
    var out = [];
    var seen = {};
    function add(r, entryId) {
      if (entryId && /promoted/i.test(entryId)) return;
      var t = unwrapTweet(r);
      if (!t) return;
      if (t.promotedMetadata || (t.legacy && t.legacy.sc)) return;
      var dto = convertTweet(t, entryId);
      if (!dto || seen[dto.id]) return;
      seen[dto.id] = 1;
      out.push(dto);
    }
    function visit(node, entryId) {
      if (!node || typeof node !== 'object') return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) visit(node[i], entryId);
        return;
      }
      var eid = node.entryId ? String(node.entryId) : entryId;
      if (node.itemContent && node.itemContent.tweet_results && node.itemContent.tweet_results.result) {
        add(node.itemContent.tweet_results.result, eid);
      }
      if (node.tweet_results && node.tweet_results.result) {
        add(node.tweet_results.result, eid);
      }
      for (var k in node) {
        if (k === 'tweet_results') continue;
        var v = node[k];
        if (v && typeof v === 'object') visit(v, eid);
      }
    }
    visit(root, '');
    return out;
  }

  function findCursors(root) {
    var res = { top: '', bottom: '' };
    function visit(node) {
      if (!node || typeof node !== 'object') return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) visit(node[i]);
        return;
      }
      if (node.cursorType && typeof node.value === 'string') {
        if (node.cursorType === 'Top' && !res.top) res.top = node.value;
        if (node.cursorType === 'Bottom') res.bottom = node.value;
      }
      for (var k in node) {
        var v = node[k];
        if (v && typeof v === 'object') visit(v);
      }
    }
    visit(root);
    return res;
  }

  function handleResponse(rec, text) {
    if (!rec || typeof text !== 'string') return;
    var raw = text.replace(/^\uFEFF/, '').trim();
    if (raw.length < 2 || raw.charAt(0) !== '{') return;
    var json;
    try { json = JSON.parse(raw); } catch (e) { return; }
    if (json && json.errors && json.errors.length && !json.data) {
      b2('onGraphQLError', rec.op, JSON.stringify(json.errors.slice(0, 3)).slice(0, 600));
      return; // GraphQL error without data: keep existing native UI untouched
    }
    var tweets = extractTweets(json);
    var users = extractUsers(json);
    var cursors = findCursors(json);
    if (rec.op === 'HomeTimeline' || rec.op === 'HomeLatestTimeline') {
      META.lastHomeOp = rec.op;
      if (!META.cursors.homeByOp) META.cursors.homeByOp = {};
      if (cursors.bottom) {
        META.cursors.homeByOp[rec.op] = cursors.bottom;
        META.cursors.homeBottom = cursors.bottom;
        META.cursors.homeBottomOp = rec.op;
      }
      META.lastHomeAt = Date.now();
    }
    if (rec.op === 'SearchTimeline' && cursors.bottom) META.cursors.searchBottom = cursors.bottom;
    if ((rec.op === 'UserTweets' || rec.op === 'UserOriginalsTimeline') && cursors.bottom) META.cursors.userBottom = cursors.bottom;
    var profile = extractProfile(json);
    if (profile && rec.op === 'Viewer') META.selfProfile = profile;
    var payload = { op: rec.op, focalId: rec.focalId || '', rawQuery: rec.rawQuery || '', product: rec.product || '' };
    if (profile) payload.profile = profile;
    if (tweets.length) payload.tweets = tweets;
    if (users.length) payload.users = users;
    if (cursors.bottom) payload.bottomCursor = cursors.bottom;
    if (rec.append) payload.append = true;
    if (rec.tag) payload.reqTag = rec.tag;
    if (rec.op === 'HomeTimeline' || rec.op === 'HomeLatestTimeline') {
      payload.home = true;
      payload.homeOp = rec.op;
      payload.homeTab = rec.op === 'HomeLatestTimeline' ? 'following' : 'foryou';
    }
    if (rec.op === 'CreateFriendship') {
      payload.following = true;
      if (rec.targetUserId) payload.followUserId = rec.targetUserId;
    } else if (rec.op === 'DestroyFriendship') {
      payload.following = false;
      if (rec.targetUserId) payload.followUserId = rec.targetUserId;
    }
    var needSend = tweets.length > 0 ||
      rec.op === 'SearchTimeline' || rec.op === 'TweetDetail' ||
      rec.op === 'HomeTimeline' || rec.op === 'HomeLatestTimeline' ||
      rec.op === 'UserByScreenName' || rec.op === 'UserTweets' || rec.op === 'UserOriginalsTimeline' ||
      rec.op === 'Viewer' || rec.op === 'CreateFriendship' || rec.op === 'DestroyFriendship' ||
      rec.op === 'FavoriteTweet' || rec.op === 'UnfavoriteTweet' ||
      rec.op === 'CreateRetweet' || rec.op === 'DeleteRetweet' ||
      rec.op === 'CreateTweet' || rec.op === 'CreateBookmark' || rec.op === 'DeleteBookmark';
    if (needSend) b2('onGraphQLData', rec.op, JSON.stringify(payload));
  }

  // ---------- fetch hook ----------

  var origFetch = window.fetch;
  if (typeof origFetch === 'function') {
    window.fetch = function (input, init) {
      var url = '', method = 'GET', headers = {}, bodyStr = null;
      try {
        if (typeof input === 'string') url = input;
        else if (input && input.url) url = input.url;
        method = String((init && init.method) || (input && input.method) || 'GET').toUpperCase();
        var h = (init && init.headers) || (input && input.headers) || null;
        if (h) {
          if (typeof h.forEach === 'function') {
            h.forEach(function (v, k) { headers[String(k).toLowerCase()] = String(v); });
          } else {
            Object.keys(h).forEach(function (k) { headers[String(k).toLowerCase()] = String(h[k]); });
          }
        }
        if (init && typeof init.body === 'string') bodyStr = init.body;
      } catch (e) {}
      var isGql = /\/graphql\//.test(url);
      var rec = null;
      if (isGql) { try { rec = recordRequest(url, method, headers, bodyStr); } catch (e) {} }
      if (isGql && rec && !bodyStr && input && typeof input.clone === 'function') {
        try {
          var cloned = input.clone();
          if (cloned && typeof cloned.text === 'function') {
            cloned.text().then(function (t) {
              try { if (t) applyBody(rec, t); } catch (e) {}
            }).catch(function () {});
          }
        } catch (e) {}
      }
      var p = origFetch.apply(this, arguments);
      if (isGql && rec && p && typeof p.then === 'function') {
        try {
          p.then(function (resp) {
            try {
              if (!resp) return;
              var ct = '';
              try { ct = (resp.headers && resp.headers.get && resp.headers.get('content-type')) || ''; } catch (e) {}
              if (resp.ok || ct.indexOf('json') >= 0) {
                resp.clone().text().then(function (t) {
                  try { handleResponse(rec, t); } catch (e) {}
                }).catch(function () {});
              }
            } catch (e) {}
          }).catch(function () {});
        } catch (e) {}
      }
      return p;
    };
  }

  // ---------- XHR hook ----------

  var OrigXHR = window.XMLHttpRequest;
  if (OrigXHR && OrigXHR.prototype) {
    var origOpen = OrigXHR.prototype.open;
    var origSend = OrigXHR.prototype.send;
    var origSetHeader = OrigXHR.prototype.setRequestHeader;
    OrigXHR.prototype.open = function (method, url) {
      try { this.__xfw = { method: String(method || 'GET').toUpperCase(), url: String(url), headers: {} }; } catch (e) {}
      return origOpen.apply(this, arguments);
    };
    OrigXHR.prototype.setRequestHeader = function (k, v) {
      try { if (this.__xfw) this.__xfw.headers[String(k).toLowerCase()] = String(v); } catch (e) {}
      return origSetHeader.apply(this, arguments);
    };
    OrigXHR.prototype.send = function (body) {
      var x = this;
      try {
        if (x.__xfw && /\/graphql\//.test(x.__xfw.url)) {
          var b = typeof body === 'string' ? body : null;
          x.__xfw.rec = recordRequest(x.__xfw.url, x.__xfw.method, x.__xfw.headers, b);
          x.addEventListener('load', function () {
            try {
              if (x.__xfw && x.__xfw.rec) {
                var t = (x.responseType === '' || x.responseType === 'text') ? x.responseText : '';
                if (t) handleResponse(x.__xfw.rec, t);
              }
            } catch (e) {}
          });
        }
      } catch (e) {}
      return origSend.apply(this, arguments);
    };
  }

  // ---------- Native-callable API ----------

  function cookieVal(name) {
    try {
      var m = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]+)'));
      return m ? decodeURIComponent(m[1]) : '';
    } catch (e) { return ''; }
  }

  function buildHeaders() {
    var h = {};
    for (var k in (META.headers || {})) h[k] = META.headers[k];
    // Never invent a static bearer token: reuse the real request headers captured from the page.
    if (!h['authorization']) {
      throw new Error('缺少鉴权请求头，请刷新页面或先浏览一次时间线后重试');
    }
    if (!h['x-csrf-token']) {
      var ct0 = cookieVal('ct0');
      if (ct0) h['x-csrf-token'] = ct0;
    }
    if (!h['x-twitter-active-user']) h['x-twitter-active-user'] = 'yes';
    if (!h['x-twitter-auth-type']) h['x-twitter-auth-type'] = 'OAuth2Session';
    if (!h['x-twitter-client-language']) h['x-twitter-client-language'] = 'en';
    h['content-type'] = 'application/json';
    return h;
  }

  function getQueryId(op) {
    if (QUERIES && QUERIES[op]) return QUERIES[op];
    if (META.ops[op] && META.ops[op].qid) return META.ops[op].qid;
    return '';
  }

  var MUTATION_OPS = {
    FavoriteTweet: 1, UnfavoriteTweet: 1, CreateRetweet: 1, DeleteRetweet: 1,
    CreateTweet: 1, CreateBookmark: 1, DeleteBookmark: 1,
    CreateFriendship: 1, DestroyFriendship: 1
  };
  function isMutationOp(op) { return !!MUTATION_OPS[op]; }

  function doFetch(op, qid, bodyObj, appendFlag, tag) {
    var url = 'https://x.com/i/api/graphql/' + qid + '/' + op;
    var init = {
      method: 'POST',
      headers: buildHeaders(),
      body: JSON.stringify(bodyObj),
      credentials: 'include'
    };
    function attempt() {
      var p;
      // 每次尝试（包括自动重试）都重新设置标记，避免首次 fetch 消费后 append 信息丢失
      if (typeof appendFlag === 'boolean' || tag) META.flags[op] = { append: !!appendFlag, tag: tag || '' };
      META._inNativeFetch = true;
      try {
        p = window.fetch(url, init);
      } finally {
        META._inNativeFetch = false;
      }
      return p.then(function (resp) {
        if (!resp.ok) {
          return resp.text().then(function (t) {
            throw new Error('HTTP ' + resp.status + ' ' + String(t || '').slice(0, 120));
          });
        }
        return resp.text().then(function (t) {
          var parsed;
          try { parsed = JSON.parse(t); } catch (e) { throw new Error('接口返回异常（非 JSON）'); }
          if (!parsed || typeof parsed !== 'object') throw new Error('接口返回空数据');
          if (parsed.errors && parsed.errors.length) {
            var msgs = [];
            for (var i = 0; i < parsed.errors.length && i < 3; i++) {
              var er = parsed.errors[i];
              var m = er && (er.message || er.code || er.extensions && er.extensions.code);
              if (m) msgs.push(String(m));
            }
            var errText = msgs.join('; ') || 'GraphQL 请求失败';
            if (isMutationOp(op) || !parsed.data) throw new Error(errText);
          }
          if (!parsed.data) throw new Error('接口返回空数据');
          return parsed;
        });
      });
    }
    return attempt().catch(function (err) {
      var msg = String((err && err.message) || err || '');
      if (!isMutationOp(op) && /Failed to fetch|NetworkError|Load failed|network/i.test(msg)) {
        // one retry after a short delay for transient network failures
        return new Promise(function (resolve) { setTimeout(resolve, 450); }).then(attempt);
      }
      throw err;
    });
  }

  function waitForQuery(op) {
    var existing = getQueryId(op);
    if (existing) return Promise.resolve(existing);
    var timeout = (typeof window.__XFW_WAIT_QID_MS__ === 'number') ? window.__XFW_WAIT_QID_MS__ : 12000;
    return new Promise(function (resolve, reject) {
      var start = Date.now();
      var timer = setInterval(function () {
        var q = getQueryId(op);
        if (q) {
          clearInterval(timer);
          resolve(q);
        } else if (Date.now() - start >= timeout) {
          clearInterval(timer);
          reject(new Error('缺少接口编号 ' + op));
        }
      }, 200);
    });
  }

  function featuresFor(op) {
    var t = META.templates[op];
    return (t && t.features) || (META.opFeatures && META.opFeatures[op]) || META.features || {};
  }

  function bodyFor(op, variables) {
    var t = META.templates[op];
    var b = { variables: variables, features: featuresFor(op) };
    var ft = (t && t.fieldToggles) || (META.opFieldToggles && META.opFieldToggles[op]) || META.fieldToggles || null;
    if (ft) b.fieldToggles = ft;
    return b;
  }

  function templateVars(op) {
    var t = META.templates[op];
    if (!t || !t.variables) return null;
    try { return JSON.parse(JSON.stringify(t.variables)); } catch (e) { return null; }
  }

  function fillDefaults(v, defaults) {
    for (var k in defaults) {
      if (v[k] === undefined) v[k] = defaults[k];
    }
    return v;
  }

  function doMutate(op, variables) {
    return waitForQuery(op).then(function (qid) {
      return doFetch(op, qid, bodyFor(op, variables), false);
    });
  }

  function doRead(op, variables, opts) {
    return waitForQuery(op).then(function (qid) {
      return doFetch(op, qid, bodyFor(op, variables), !!(opts && opts.append), opts && opts.tag);
    });
  }

  function homeTemplateFor(op) {
    var tplVars = null;
    if (META.templates[op]) tplVars = META.templates[op].variables;
    var v;
    try { v = tplVars ? JSON.parse(JSON.stringify(tplVars)) : {}; } catch (e) { v = {}; }
    if (Object.keys(v).length === 0) {
      v = {
        count: 20, includePromotedContent: false, latestControlAvailable: true,
        withCommunity: true, requestContext: 'launch', withQuickPromoteEligibilityTweetFields: true
      };
    }
    return { op: op, variables: v };
  }

  function homeTemplate(preferredOp) {
    var op = null, tplVars = null;
    var candidates = [];
    function addCandidate(o) {
      if (!o || candidates.indexOf(o) >= 0) return;
      if (META.templates[o] || getQueryId(o)) candidates.push(o);
    }
    addCandidate(preferredOp);
    addCandidate(META.lastHomeOp);
    addCandidate(META.cursors.homeBottomOp);
    addCandidate('HomeTimeline');
    addCandidate('HomeLatestTimeline');
    if (candidates.length) {
      op = candidates[0];
      if (META.templates[op]) tplVars = META.templates[op].variables;
    }
    var v;
    try { v = tplVars ? JSON.parse(JSON.stringify(tplVars)) : {}; } catch (e) { v = {}; }
    if (Object.keys(v).length === 0) {
      v = {
        count: 20, includePromotedContent: false, latestControlAvailable: true,
        withCommunity: true, requestContext: 'launch', withQuickPromoteEligibilityTweetFields: true
      };
    }
    return { op: op, variables: v };
  }

  function isHomeOp(op) {
    return op === 'HomeTimeline' || op === 'HomeLatestTimeline';
  }

  function doRefreshHome(tag, preferredOp) {
    var explicit = isHomeOp(preferredOp);
    var hb = explicit ? homeTemplateFor(preferredOp) : homeTemplate();
    if (!hb.op) return Promise.reject(new Error('缺少接口编号 HomeTimeline'));
    try { delete hb.variables.cursor; } catch (e) {}
    var p = doRead(hb.op, hb.variables, { append: false, tag: tag || '' });
    if (explicit) {
      // 双时间线模式下每个标签页固定使用自己的 operation，失败也不能回退到另一条时间线。
      return p;
    }
    return p.catch(function (err) {
      // Legacy callers without an explicit op: if the current op failed at the HTTP layer, retry once with the alternate op.
      var alt = hb.op === 'HomeTimeline' ? 'HomeLatestTimeline' : 'HomeTimeline';
      var msg = String((err && err.message) || err || '');
      if (!getQueryId(alt) || !/^HTTP /.test(msg)) throw err;
      var hb2 = homeTemplateFor(alt);
      try { delete hb2.variables.cursor; } catch (e) {}
      log('refreshHome retry with ' + alt + ' after ' + msg.slice(0, 80));
      return doRead(alt, hb2.variables, { append: false, tag: tag || '' });
    });
  }

  function doLoadMoreHome(tag, fallbackCursor, preferredOp) {
    var explicit = isHomeOp(preferredOp);
    var op = explicit ? preferredOp : '';
    var cur = '';
    if (explicit) {
      var byOp = META.cursors.homeByOp || {};
      cur = byOp[op] || (META.cursors.homeBottomOp === op ? META.cursors.homeBottom : '') || String(fallbackCursor || '');
    } else {
      // Cursor and operation must come from the same timeline response; mixing HomeTimeline with a
      // HomeLatestTimeline cursor (or vice versa) makes X return an empty/error page.
      op = META.cursors.homeBottomOp || META.lastHomeOp || '';
      cur = META.cursors.homeBottom || String(fallbackCursor || '');
    }
    if (!cur) return Promise.reject(new Error('没有更多内容了'));
    var hb = explicit ? homeTemplateFor(op) : homeTemplate(op);
    if (!hb.op) return Promise.reject(new Error('缺少接口编号 HomeTimeline'));
    hb.variables.cursor = cur;
    return doRead(hb.op, hb.variables, { append: true, tag: tag || '' });
  }

  function doLoadMoreUserTweets(userId, cursor, tag) {
    var op = META.templates['UserOriginalsTimeline'] ? 'UserOriginalsTimeline'
      : (META.templates['UserTweets'] ? 'UserTweets'
      : (getQueryId('UserOriginalsTimeline') ? 'UserOriginalsTimeline' : 'UserTweets'));
    var uv = templateVars(op) || {};
    fillDefaults(uv, {
      userId: String(userId),
      count: 20,
      includePromotedContent: false,
      withQuickPromoteEligibilityTweetFields: true,
      withVoice: true,
      withV2Timeline: true
    });
    uv.userId = String(userId);
    if (cursor) uv.cursor = String(cursor);
    else { try { delete uv.cursor; } catch (e) {} }
    return doRead(op, uv, { append: !!cursor, tag: tag || '' });
  }

  function doUserByScreenName(screenName, tag) {
    var uv = templateVars('UserByScreenName') || {};
    fillDefaults(uv, { screen_name: String(screenName), withGrokTranslatedBio: true });
    uv.screen_name = String(screenName);
    return doRead('UserByScreenName', uv, { append: false, tag: tag || '' });
  }

  // Clicks the profile page's own Follow/Following button so X's React app performs the
  // correctly-signed mutation; the response is then observed normally by handleResponse.
  function doFollowPage(userId, want) {
    return new Promise(function (resolve, reject) {
      try {
        var uid = String(userId || '');
        var exact = want ? (uid ? uid + '-follow' : 'follow') : (uid ? uid + '-unfollow' : 'unfollow');
        var btn = null;
        if (uid) {
          btn = document.querySelector('[data-testid="' + exact + '"]');
        }
        if (!btn) {
          var suffix = want ? '-follow' : '-unfollow';
          var list = document.querySelectorAll('[data-testid$="' + suffix + '"]');
          for (var i = 0; i < list.length && !btn; i++) btn = list[i];
        }
        if (!btn) {
          // Newer X web builds sometimes expose a plain data-testid or localized label.
          var root = document.querySelector('[data-testid="primaryColumn"]') || document;
          var nodes = root.querySelectorAll('button,[role="button"],[data-testid]');
          var best = null, bestTop = 1e9;
          for (var j = 0; j < nodes.length; j++) {
            var el = nodes[j];
            var tid = (el.getAttribute && el.getAttribute('data-testid')) || '';
            var aria = ((el.getAttribute && el.getAttribute('aria-label')) || '').toLowerCase().trim();
            var txt = ((el.innerText || el.textContent || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
            var match = false;
            if (want) {
              match = tid === 'follow' || tid === 'profile-follow' || tid === 'profileFollow'
                || aria === 'follow' || aria.indexOf('follow @') === 0
                || txt === 'follow' || txt === '关注';
            } else {
              match = tid === 'unfollow' || tid === 'profile-unfollow'
                || aria === 'following' || aria.indexOf('following @') === 0
                || aria === 'unfollow @' + uid
                || txt === 'following' || txt === 'unfollow' || txt === '正在关注' || txt === '取消关注';
            }
            if (!match) continue;
            var r = el.getBoundingClientRect ? el.getBoundingClientRect() : {top: 0};
            if (r.top < bestTop) { bestTop = r.top; best = el; }
          }
          btn = best;
        }
        if (!btn && want && document.querySelector('[data-testid$="-unfollow"]')) {
          resolve(true); return;
        }
        if (!btn) {
          reject(new Error(want ? '未找到关注按钮，请刷新个人主页后重试' : '未找到正在关注按钮，请刷新后重试'));
          return;
        }
        btn.click();
        if (want) { resolve(true); return; }
        // Clicking Following in X's web UI opens a menu with an "Unfollow" item; only clicking
        // that item performs DestroyFriendship. Verify either the menu click or a direct state flip.
        var tries = 0;
        function findConfirmItem() {
          var nodes = document.querySelectorAll('[role="menuitem"],[data-testid="Dropdown"] button,[data-testid="confirmationSheetConfirm"],button');
          for (var i = 0; i < nodes.length; i++) {
            var el = nodes[i];
            if (el === btn) continue;
            var tx = String(el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
            if (tx.indexOf('unfollow') >= 0 || tx.indexOf('取消关注') >= 0 || tx.indexOf('停止关注') >= 0) return el;
          }
          return null;
        }
        function pollConfirm() {
          var item = findConfirmItem();
          if (item) {
            item.click();
            resolve(true);
            return;
          }
          if (++tries >= 10) {
            var nowFollow = uid ? document.querySelector('[data-testid="' + uid + '-follow"]') : null;
            if (nowFollow) { resolve(true); return; }
            reject(new Error('未找到取消关注确认选项，请刷新个人主页后重试'));
            return;
          }
          setTimeout(pollConfirm, 120);
        }
        setTimeout(pollConfirm, 100);
      } catch (e) {
        reject(e);
      }
    });
  }

  // Prefer the native GraphQL friendship mutation (works for both follow and unfollow and reports
  // real GraphQL errors). Fall back to the page's own button only when no query id is known yet.
  function doFollowNative(userId, want) {
    var uid = String(userId || '');
    if (!uid) return Promise.reject(new Error('缺少用户 ID'));
    var op = want ? 'CreateFriendship' : 'DestroyFriendship';
    if (getQueryId(op)) {
      var fv = templateVars(op) || {};
      fv.user_id = uid;
      return doMutate(op, fv);
    }
    return doFollowPage(uid, want);
  }

  function doLoadMore(op, tag) {
    if (!op) op = '';
    var cur = '';
    if (op === 'HomeTimeline' || op === 'HomeLatestTimeline' || op === '') {
      return doLoadMoreHome(tag);
    }
    if (op === 'SearchTimeline') {
      if (!META.lastSearchBody) return Promise.reject(new Error('没有更多内容了'));
      cur = META.cursors.searchBottom || '';
      if (!cur) return Promise.reject(new Error('没有更多内容了'));
      var b = JSON.parse(JSON.stringify(META.lastSearchBody));
      b.variables.cursor = cur;
      return doRead('SearchTimeline', b.variables, { append: true, tag: tag || '' });
    }
    return Promise.reject(new Error('不支持的加载更多'));
  }

  function nativeCall(method, argsStr) {
    var args = {};
    try { args = JSON.parse(argsStr || '{}'); } catch (e) {}
    var txId = args.txId || '';
    function finish(p, withData) {
      p.then(function (res) {
        b1('onAction', JSON.stringify({ txId: txId, ok: true, method: method }));
      }).catch(function (err) {
        b1('onAction', JSON.stringify({ txId: txId, ok: false, method: method, error: String((err && err.message) || err) }));
      });
    }
    try {
      if (method === 'like') {
        finish(doMutate(args.want ? 'FavoriteTweet' : 'UnfavoriteTweet', { tweet_id: String(args.id) }), false);
      } else if (method === 'retweet') {
        var vars = args.want
          ? { tweet_id: String(args.id), dark_request: false }
          : { source_tweet_id: String(args.id), tweet_id: String(args.id) };
        finish(doMutate(args.want ? 'CreateRetweet' : 'DeleteRetweet', vars), false);
      } else if (method === 'bookmark') {
        finish(doMutate(args.want ? 'CreateBookmark' : 'DeleteBookmark', { tweet_id: String(args.id) }), false);
      } else if (method === 'reply') {
        var text = String(args.text || '');
        if (!text) { b1('onAction', JSON.stringify({ txId: txId, ok: false, method: method, error: '内容不能为空' })); return; }
        var rv = templateVars('CreateTweet') || {};
        rv.tweet_text = text;
        rv.media = { media_entities: [], possibly_sensitive: false };
        if (!rv.semantic_annotation_ids) rv.semantic_annotation_ids = [];
        rv.reply = { in_reply_to_tweet_id: String(args.id), exclude_reply_user_ids: [] };
        rv.dark_request = false;
        if (rv.disallowed_reply_options === undefined) rv.disallowed_reply_options = null;
        finish(doMutate('CreateTweet', rv), false);
      } else if (method === 'compose') {
        var ctext = String(args.text || '');
        if (!ctext) { b1('onAction', JSON.stringify({ txId: txId, ok: false, method: method, error: '内容不能为空' })); return; }
        var cv = templateVars('CreateTweet') || {};
        cv.tweet_text = ctext;
        cv.media = { media_entities: [], possibly_sensitive: false };
        if (!cv.semantic_annotation_ids) cv.semantic_annotation_ids = [];
        try { delete cv.reply; } catch (e) {}
        cv.dark_request = false;
        if (cv.disallowed_reply_options === undefined) cv.disallowed_reply_options = null;
        finish(doMutate('CreateTweet', cv), false);
      } else if (method === 'detail') {
        var dv = templateVars('TweetDetail') || {};
        fillDefaults(dv, {
          referrer: 'tweet',
          with_rux_injections: false,
          includePromotedContent: false,
          withCommunity: true,
          withQuickPromoteEligibilityTweetFields: true,
          withBirdwatchNotes: true,
          withVoice: true,
          withV2Timeline: true
        });
        dv.focalTweetId = String(args.id);
        if (!dv.controller_data) dv.controller_data = String(args.id);
        if (args.cursor) dv.cursor = String(args.cursor);
        else { try { delete dv.cursor; } catch (e) {} }
        finish(doRead('TweetDetail', dv, { append: !!args.cursor }), false);
      } else if (method === 'search') {
        var sv = templateVars('SearchTimeline') || {};
        fillDefaults(sv, { count: 20, querySource: 'typed_query', withGrokTranslatedBio: false });
        sv.rawQuery = String(args.q || '');
        sv.product = args.product || 'Top';
        try { delete sv.cursor; } catch (e) {}
        META.lastSearchBody = { variables: sv };
        finish(doRead('SearchTimeline', sv, { append: false }), false);
      } else if (method === 'refreshHome') {
        finish(doRefreshHome(txId, args.op || ''), false);
      } else if (method === 'loadMoreHome') {
        finish(doLoadMoreHome(txId, args.cursor || '', args.op || ''), false);
      } else if (method === 'loadMore') {
        finish(doLoadMore(String(args.op || ''), txId), false);
      } else if (method === 'userTweets') {
        finish(doLoadMoreUserTweets(args.userId, args.cursor, args.tag || txId), false);
      } else if (method === 'profile') {
        finish(doUserByScreenName(args.screenName, args.tag || txId), false);
      } else if (method === 'follow') {
        finish(doFollowNative(String(args.userId || ''), !!args.want), false);
      } else {
        b1('onAction', JSON.stringify({ txId: txId, ok: false, method: method, error: '未知操作' }));
      }
    } catch (e) {
      b1('onAction', JSON.stringify({ txId: txId, ok: false, method: method, error: String(e) }));
    }
  }

  function ensureReady() {
    try {
      var auth = '';
      if (INIT && typeof INIT.auth === 'boolean') {
        auth = INIT.auth ? '1' : '';
      } else {
        auth = cookieVal('auth_token') || (document.cookie.indexOf('auth_token=') >= 0 ? '1' : '');
        if (!auth && B && typeof B.hasAuth === 'function') {
          try { auth = B.hasAuth() ? '1' : ''; } catch (e) {}
        }
      }
      b2('onReady', location.href, auth ? '1' : '0');
    } catch (e) {}
  }

  function reportScripts() {
    var urls = {};
    try {
      var els = document.querySelectorAll('script[src]');
      for (var i = 0; i < els.length; i++) {
        var s = els[i].getAttribute('src');
        if (s && s.indexOf('.js') >= 0) {
          if (s.charAt(0) === '/') s = location.origin + s;
          urls[s] = 1;
        }
      }
      var res = (window.performance && performance.getEntriesByType) ? performance.getEntriesByType('resource') : [];
      for (var j = 0; j < res.length; j++) {
        var n = (res[j] && res[j].name) || '';
        if (/\.js(\?|$)/.test(n) && /(twimg\.com|x\.com|twitter\.com)/.test(n)) urls[n] = 1;
      }
    } catch (e) {}
    var list = Object.keys(urls);
    if (list.length > 120) list = list.slice(0, 120);
    b1('onScripts', JSON.stringify(list));
  }

  function getProfileUrl() {
    try {
      var el = document.querySelector('[data-testid="DashButton_ProfileIcon_Link"]');
      if (el) {
        var a = el.closest ? el.closest('a') : null;
        if (a && a.href) return a.href;
        if (el.getAttribute && el.getAttribute('href')) return el.href || el.getAttribute('href');
        var inner = el.querySelector ? el.querySelector('a[href]') : null;
        if (inner && inner.href) return inner.href;
      }
      var links = document.querySelectorAll('a[href]');
      for (var i = 0; i < links.length && i < 400; i++) {
        if (links[i].querySelector && links[i].querySelector('[data-testid="DashButton_ProfileIcon_Link"]')) return links[i].href;
      }
      if (META.selfProfile && META.selfProfile.screenName) return 'https://x.com/' + META.selfProfile.screenName;
    } catch (e) {}
    return '';
  }

  window.XFW = {
    nativeCall: nativeCall,
    refreshHome: function () { return doRefreshHome().then(function () { return true; }); },
    setQueries: function (json) {
      try {
        var obj = JSON.parse(json || '{}');
        for (var k in obj) { if (obj[k]) QUERIES[k] = obj[k]; }
        b1('log', '[hook] queries merged: ' + Object.keys(obj).length);
      } catch (e) {}
    },
    setAuth: function (v) {
      var b = !!v;
      INIT.auth = b;
      if (window.__XFW_INIT__) window.__XFW_INIT__.auth = b;
    },
    getState: function () {
      var ops = {};
      for (var k in META.ops) ops[k] = META.ops[k].qid;
      for (var q in QUERIES) if (!ops[q]) ops[q] = QUERIES[q];
      var authed = (INIT && typeof INIT.auth === 'boolean')
        ? INIT.auth
        : (document.cookie.indexOf('auth_token=') >= 0);
      return JSON.stringify({
        url: location.href,
        hasFeatures: !!META.features,
        hasHeaders: Object.keys(META.headers || {}).length > 0,
        ops: ops,
        templates: Object.keys(META.templates || {}),
        cursors: Object.keys(META.cursors || {}),
        auth: authed
      });
    },
    reportScripts: reportScripts,
    getProfileUrl: getProfileUrl
  };

  // Periodic lightweight reporting of scripts (until native says complete).
  setTimeout(reportScripts, 2500);
  setTimeout(reportScripts, 7000);
  setTimeout(ensureReady, 1200);
  log('hook installed at ' + location.href);
})();