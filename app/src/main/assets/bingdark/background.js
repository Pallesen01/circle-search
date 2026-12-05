// Bing only shows its dark theme when its SRCHHPGUSR cookie holds THEME=1, so add that to
// requests to Bing while the phone is in dark mode. Only the request header changes.
const dark = matchMedia("(prefers-color-scheme: dark)");

function withDarkTheme(cookie) {
  const m = /(^|;\s*)SRCHHPGUSR=([^;]*)/.exec(cookie || "");
  if (!m) return (cookie ? cookie + "; " : "") + "SRCHHPGUSR=THEME=1";
  const parts = m[2].split("&").filter(p => p && !p.startsWith("THEME="));
  const value = ["THEME=1", ...parts].join("&");
  return cookie.slice(0, m.index) + m[1] + "SRCHHPGUSR=" + value + cookie.slice(m.index + m[0].length);
}

browser.webRequest.onBeforeSendHeaders.addListener(details => {
  if (!dark.matches) return {};
  const headers = details.requestHeaders;
  const c = headers.find(h => h.name.toLowerCase() === "cookie");
  if (c) c.value = withDarkTheme(c.value);
  else headers.push({ name: "Cookie", value: withDarkTheme("") });
  return { requestHeaders: headers };
}, { urls: ["*://*.bing.com/*"], types: ["main_frame", "sub_frame", "xmlhttprequest"] }, ["blocking", "requestHeaders"]);
