const fs = require('fs');
const vm = require('vm');
const src = fs.readFileSync(__dirname + '/../app/src/main/assets/xfw_hook.js', 'utf8');

const calls = [];
const sandbox = { console };
sandbox.window = sandbox;
sandbox.location = { href: 'https://x.com/home', origin: 'https://x.com' };
sandbox.document = { cookie: 'auth_token=abc; ct0=tok', querySelectorAll: () => [], querySelector: () => null };
sandbox.performance = { getEntriesByType: () => [] };
sandbox.setTimeout = setTimeout;
sandbox.setInterval = setInterval;
sandbox.clearInterval = clearInterval;
sandbox.__XFW_WAIT_QID_MS__ = 300;
sandbox.XFWAndroid = {
  log: (m) => calls.push(['log', m]),
  onGraphQLMeta: (op, qid, meta) => calls.push(['meta', op, qid, meta]),
  onGraphQLData: (op, payload) => calls.push(['data', op, JSON.parse(payload)]),
  onGraphQLError: (op, err) => calls.push(['gqlerr', op, err]),
  onAction: (json) => calls.push(['action', JSON.parse(json)]),
  onReady: (url, auth) => calls.push(['ready', url, auth]),
  onScripts: (j) => calls.push(['scripts', j]),
  getQueriesJson: () => '{}',
  hasAuth: () => true,
  onGraphQLMeta2: () => {}
};
let nextResp = {};
let requests = [];
async function mockFetch(url, init) {
  const u = typeof url === 'string' ? url : url.url;
  requests.push({ url: u, init: init || { body: url && url._body } });
  const key = Object.keys(nextResp).find(k => u.indexOf('/' + k) >= 0) || '';
  const text = JSON.stringify(nextResp[key] || {});
  return { ok: true, headers: { get: () => 'application/json' }, text: async () => text, clone() { return this; } };
}
sandbox.fetch = mockFetch;
class XHR { open(){} send(){} setRequestHeader(){} addEventListener(){} }
sandbox.XMLHttpRequest = XHR;
vm.createContext(sandbox);
vm.runInContext(src, sandbox);
const X = sandbox.XFW;

function assert(cond, name) {
  if (!cond) { console.log('FAIL: ' + name); process.exitCode = 1; }
  else console.log('PASS: ' + name);
}

(async () => {
  // 1. Home via Request-like object with async body (features/variables not in init)
  const homeBody = { variables: { count: 20, includePromotedContent: false }, features: { rweb_video_screen_enabled: true, creator_subscriptions_tweet_preview_api_enabled: false }, fieldToggles: { withArticleRichContentState: true } };
  const fakeReq = { url: 'https://x.com/i/api/graphql/QID_HOME/HomeTimeline', method: 'POST', headers: { forEach: (cb) => { cb('Bearer xxx', 'authorization'); cb('tok', 'x-csrf-token'); } }, clone() { return { text: async () => JSON.stringify(homeBody) }; } };
  nextResp = { HomeTimeline: { data: { home: { instructions: [{ entries: [
    { entryId: 'tweet-1', content: { itemContent: { tweet_results: { result: { rest_id: '1', legacy: { full_text: 'hello new schema', created_at: 'Wed Dec 16 10:00:00 +0000 2026', favorite_count: 5, extended_entities: { media: [{ type: 'photo', media_url_https: 'https://pbs.twimg.com/media/a.jpg' }] } }, core: { user_results: { result: { __typename: 'User', rest_id: 'u1', is_blue_verified: true, core: { screen_name: 'jack', name: 'Jack New' }, avatar: { image_url: 'https://pbs.twimg.com/profile_images/1/a_normal.jpg' } } } } } } } } },
    { entryId: 'tweet-2', content: { itemContent: { tweet_results: { result: { rest_id: '2', legacy: { full_text: 'legacy schema', created_at: '', favorite_count: 1 }, core: { user_results: { result: { __typename: 'User', rest_id: 'u2', legacy: { screen_name: 'old', name: 'Old User', profile_image_url_https: 'https://pbs.twimg.com/profile_images/2/b_normal.jpg' }, is_blue_verified: false } } } } } } } },
    { entryId: 'promoted-tweet-9', content: { itemContent: { tweet_results: { result: { rest_id: '9', legacy: { full_text: 'ad', promotedMetadata: {} } } } } } },
    { entryId: 'cursor-bottom-1', content: { entryType: 'TimelineTimelineCursor', cursorType: 'Bottom', value: 'CURSOR_1' } }
  ] }] } } } };
  const p = sandbox.fetch(fakeReq, {}); // Request-like input, init without body
  await p; await new Promise(r => setImmediate(r)); await new Promise(r => setImmediate(r));
  const homeMeta = calls.find(c => c[0] === 'meta' && c[1] === 'HomeTimeline');
  assert(homeMeta && homeMeta[2] === 'QID_HOME', 'captures HomeTimeline meta');
  const homeData = calls.find(c => c[0] === 'data' && c[1] === 'HomeTimeline');
  assert(homeData && homeData[2].tweets.length === 2, 'filters promoted, yields 2 tweets');
  const t1 = homeData[2].tweets[0], t2 = homeData[2].tweets[1];
  assert(t1.screenName === 'jack' && t1.name === 'Jack New', 'parses new core user schema');
  assert(t1.avatar === 'https://pbs.twimg.com/profile_images/1/a_x96.jpg', 'parses new avatar schema with _x96');
  assert(t1.verified === true && t1.media.length === 1, 'parses verified/media');
  assert(t2.screenName === 'old' && t2.name === 'Old User' && t2.avatar.indexOf('_x96') >= 0, 'parses legacy user schema');
  assert(homeData[2].bottomCursor === 'CURSOR_1', 'captures bottom cursor');
  const state1 = JSON.parse(X.getState());
  assert(state1.hasFeatures === true, 'state reports captured features');

  // 2. detail uses captured features and template variables
  X.setQueries(JSON.stringify({ TweetDetail: 'QID_DETAIL', FavoriteTweet: 'QID_FAV', UnfavoriteTweet: 'QID_UNFAV', CreateRetweet: 'QID_RT' }));
  const bodyBefore = requests.length;
  nextResp = { TweetDetail: { data: { threaded_conversation_with_injections_v2: { instructions: [{ entries: [
    { entryId: 'tweet-1', content: { itemContent: { tweet_results: { result: { rest_id: '1', legacy: { full_text: 'hello new schema' }, core: { user_results: { result: { rest_id: 'u1', core: { screen_name: 'jack', name: 'Jack New' }, avatar: { image_url: 'https://pbs.twimg.com/a.jpg' } } } } } } } } },
    { entryId: 'tweet-2', content: { itemContent: { tweet_results: { result: { rest_id: '2', legacy: { full_text: 'a reply' }, core: { user_results: { result: { rest_id: 'u2', legacy: { screen_name: 'old', name: 'Old' }, avatar: { image_url: 'https://pbs.twimg.com/b.jpg' } } } } } } } } }
  ] }] } } } };
  X.nativeCall('detail', JSON.stringify({ id: '1' }));
  await new Promise(r => setTimeout(r, 30));
  const detReq = requests[requests.length - 1];
  const detBody = JSON.parse(detReq.init.body);
  assert(detReq.url.indexOf('/TweetDetail') >= 0, 'detail calls TweetDetail endpoint');
  assert(detBody.features && detBody.features.rweb_video_screen_enabled === true, 'detail request reuses captured features');
  assert(detBody.variables.focalTweetId === '1', 'detail variables carry focalTweetId');
  const detData = calls.filter(c => c[0] === 'data' && c[1] === 'TweetDetail').pop();
  assert(detData && detData[2].focalId === '1' && detData[2].tweets.length === 2, 'detail payload has focalId and tweets');

  // 3. like uses captured headers + template body
  nextResp = { FavoriteTweet: { data: { favorite_tweet: 'Done' } } };
  X.nativeCall('like', JSON.stringify({ id: '1', want: true }));
  await new Promise(r => setTimeout(r, 30));
  const likeReq = requests[requests.length - 1];
  const likeInit = likeReq.init;
  assert(likeReq.url.indexOf('/FavoriteTweet') >= 0 && likeInit.headers['authorization'] === 'Bearer xxx' && likeInit.headers['x-csrf-token'] === 'tok', 'like reuses captured headers');
  const lastAction = calls.filter(c => c[0] === 'action').pop();
  assert(lastAction && lastAction[1].ok === true, 'like action resolves ok');

  // 4. refreshHome deletes cursor, loadMoreHome sets cursor
  nextResp = { HomeTimeline: { data: { home: { instructions: [{ entries: [] }] } } } };
  X.nativeCall('refreshHome', '{}');
  await new Promise(r => setTimeout(r, 30));
  let b = JSON.parse(requests[requests.length - 1].init.body);
  assert(b.variables.cursor === undefined && b.variables.count === 20, 'refreshHome uses template without cursor');
  X.nativeCall('loadMoreHome', '{}');
  await new Promise(r => setTimeout(r, 30));
  b = JSON.parse(requests[requests.length - 1].init.body);
  assert(b.variables.cursor === 'CURSOR_1', 'loadMoreHome sets bottom cursor');

  // 5. queryId from setQueries + search
  X.setQueries(JSON.stringify({ SearchTimeline: 'QID_SEARCH', CreateTweet: 'QID_CREATE' }));
  nextResp = { SearchTimeline: { data: { search: { instructions: [] } } } };
  X.nativeCall('search', JSON.stringify({ q: 'hello world', product: 'Top' }));
  await new Promise(r => setTimeout(r, 30));
  const sreq = requests[requests.length - 1];
  const sb = JSON.parse(sreq.init.body);
  assert(sreq.url.indexOf('/QID_SEARCH/SearchTimeline') >= 0 && sb.variables.rawQuery === 'hello world' && sb.variables.product === 'Top', 'search sends query and product');

  // 6. missing qid waits briefly then gives clear error
  X.nativeCall('bookmark', JSON.stringify({ id: '1', want: true }));
  await new Promise(r => setTimeout(r, 600));
  const fa = calls.filter(c => c[0] === 'action').pop();
  assert(fa && fa[1].ok === false && /缺少接口编号/.test(fa[1].error), 'missing qid gives clear error after wait');

  // 6b. queued call succeeds when qid arrives before timeout
  const pendingBookmark = (async () => { X.nativeCall('bookmark', JSON.stringify({ id: '2', want: true })); })();
  await new Promise(r => setTimeout(r, 80));
  X.setQueries(JSON.stringify({ CreateBookmark: 'QID_BM' }));
  await new Promise(r => setTimeout(r, 300));
  const fa2 = calls.filter(c => c[0] === 'action').pop();
  assert(fa2 && fa2[1].ok === true, 'queued call succeeds once qid arrives');
  const bmReq = requests[requests.length - 1];
  assert(bmReq.url.indexOf('/QID_BM/CreateBookmark') >= 0, 'queued call hits bookmark endpoint with new qid');

  // 7. getProfileUrl/state
  assert(typeof X.getProfileUrl() === 'string', 'getProfileUrl works');
  assert(JSON.parse(X.getState()).templates.indexOf('HomeTimeline') >= 0, 'state lists captured template');
  console.log('DONE');
})();
