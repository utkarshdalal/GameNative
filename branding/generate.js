// Regenerates every brand asset from the geometry below.
//   node generate.js <figtree-600.woff2>     (needs Playwright with Chromium)
const fs = require('fs'), path = require('path');
const { chromium } = require('playwright');

const YELLOW = '#FFCB1F', INK = '#17181C', PAPER = '#F6F5F1';
const R2 = Math.SQRT1_2, f = n => +n.toFixed(3);

// The mark: an N bent from one cable, cut square across the diagonal.
// Box is 72 x 72, centred on (0,0); the two halves are point-symmetric.
const W = 18, X = 27, TOP = 36, CUT = 5.5;
const half = s => {                                  // s=-1 left half, s=1 right half
  const p = (x, y) => `${f(-s * x)} ${f(-s * y)}`;
  return `M${p(-X, TOP)}L${p(-X, -X)}L${p(-CUT * R2, -CUT * R2)}`;
};
const markPath = half(1) + half(-1);
const stroke = (d, c, w = W) => `<path d="${d}" fill="none" stroke="${c}" stroke-width="${w}" stroke-linejoin="round"/>`;
const mark = c => stroke(markPath, c);

// Key art: the same N, with both free ends running off the canvas.
const run = len => {
  const r = 26, y = TOP + r - 10, one = s => {
    const p = (px, py) => `${f(-s * px)} ${f(-s * py)}`;
    return `M${p(-X - len, y)}L${p(-X - r, y)}A${r} ${r} 0 0 0 ${p(-X, y - r)}L${p(-X, -X)}L${p(-CUT * R2, -CUT * R2)}`;
  };
  return one(1) + one(-1);
};
const cable = c => stroke(run(4000), c);

// Wordmark "nocavo": single-weight letters, x-height 58, stroke 13.
const w = 13, h = 58, r = (h - w) / 2, c = h / 2;
const L = {
  n: [58, x => `M${x + w / 2} 0V${h}M${x + w / 2} ${c}A${r} ${r} 0 0 1 ${x + w / 2 + 2 * r} ${c}V${h}`],
  o: [58, x => `M${x + w / 2} ${c}a${r} ${r} 0 1 1 ${2 * r} 0a${r} ${r} 0 1 1 ${-2 * r} 0z`],
  c: [50, x => { const a = 0.76, cx = x + c; return `M${f(cx + r * Math.cos(a))} ${f(c - r * Math.sin(a))}A${r} ${r} 0 1 0 ${f(cx + r * Math.cos(a))} ${f(c + r * Math.sin(a))}`; }],
  a: [58, x => `M${x + w / 2} ${c}a${r} ${r} 0 1 1 ${2 * r} 0a${r} ${r} 0 1 1 ${-2 * r} 0zM${x + h - w / 2} 0V${h}`],
};
const V = [56, x => `M${x} 0h14.2l13.8 39.5l13.8 -39.5h14.2l-21.2 58h-13.6z`];
function wordmark(col) {
  let x = 0, s = '', out = ''; 
  const word = 'nocavo', kern = { no: 8, oc: 6, ca: 4, av: 5, vo: 2 };
  [...word].forEach((ch, i) => {
    if (ch === 'v') out += `<path d="${V[1](x)}" fill="${col}"/>`; else s += L[ch][1](x);
    x += (ch === 'v' ? V : L[ch])[0] + (kern[word.slice(i, i + 2)] || 0);
  });
  return { w: x, svg: stroke(s, col, w) + out };
}
const WM = wordmark(INK).w;
const svg = (vb, body, attr = '') => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${vb}"${attr}>${body}</svg>\n`;
const at = (x, y, s, b) => `<g transform="translate(${f(x)} ${f(y)}) scale(${f(s)})">${b}</g>`;
const rect = (W, H, c) => `<rect width="${W}" height="${H}" fill="${c}"/>`;

const files = {};
for (const [n, col] of [['ink', INK], ['paper', PAPER], ['yellow', YELLOW]]) {
  files[`logo/mark-${n}.svg`] = svg('-36 -36 72 72', mark(col));
  files[`logo/wordmark-${n}.svg`] = svg(`0 0 ${WM} ${h}`, wordmark(col).svg);
  files[`logo/lockup-${n}.svg`] = svg(`0 0 ${100 + WM} 72`, at(36, 36, 1, mark(col)) + at(100, 7, 1, wordmark(col).svg));
}
const icon = (S, k = 0.0078, rad = 0) => svg(`0 0 ${S} ${S}`, `<rect width="${S}" height="${S}" rx="${rad}" fill="${YELLOW}"/>` + at(S / 2, S / 2, S * k, mark(INK)));
files['icon/icon.svg'] = icon(512);
files['icon/icon-rounded.svg'] = icon(512, 0.0078, 112);

// Text is only used in raster art, so the SVG logos never depend on a font.
const text = (x, y, s, t, c, a = 'start') => `<text x="${x}" y="${y}" font-family="Figtree" font-weight="600" font-size="${s}" fill="${c}" text-anchor="${a}">${t}</text>`;
const EN = 'PC VR games, running on the headset.';
// art(): cable N at (x,y) scale s, wordmark at (wx,wy) scale ws, optional line under it
const art = (W, H, o) => svg(`0 0 ${W} ${H}`,
  rect(W, H, o.bg || YELLOW) + at(o.x, o.y, o.s, cable(o.fg || INK)) +
  (o.ws ? at(o.wx, o.wy, o.ws, wordmark(o.tc || o.fg || INK).svg) : '') +
  (o.line ? text(o.wx, o.wy + h * o.ws + o.ls * 2.1, o.ls, EN, o.tc || o.fg || INK) : ''), ` width="${W}" height="${H}"`);

const png = {
  'icon/icon-512.png': [512, 512, files['icon/icon.svg']],
  'icon/icon-1024.png': [1024, 1024, files['icon/icon.svg']],
  'icon/icon-rounded-512.png': [512, 512, files['icon/icon-rounded.svg']],
  'social/github-social-1280x640.png': [1280, 640, art(1280, 640, { x: 960, y: 320, s: 3.9, wx: 80, wy: 96, ws: 1.45, line: 1, ls: 30 })],
  'social/readme-banner-light.png': [2400, 720, art(2400, 720, { x: 1830, y: 360, s: 4.4, wx: 140, wy: 120, ws: 2.6, line: 1, ls: 50 })],
  'social/readme-banner-dark.png': [2400, 720, art(2400, 720, { bg: INK, fg: YELLOW, tc: PAPER, x: 1830, y: 360, s: 4.4, wx: 140, wy: 120, ws: 2.6, line: 1, ls: 50 })],
  'store/cover-landscape-2560x1440.png': [2560, 1440, art(2560, 1440, { x: 1780, y: 720, s: 8.6, wx: 170, wy: 210, ws: 3 })],
  'store/cover-square-1440x1440.png': [1440, 1440, art(1440, 1440, { x: 720, y: 830, s: 7.4, wx: 120, wy: 120, ws: 2.4 })],
  'store/cover-portrait-1008x1440.png': [1008, 1440, art(1008, 1440, { x: 504, y: 850, s: 7, wx: 90, wy: 110, ws: 2.25 })],
  'store/hero-3000x900.png': [3000, 900, art(3000, 900, { bg: INK, fg: YELLOW, tc: PAPER, x: 2250, y: 450, s: 5.6, wx: 180, wy: 150, ws: 3 })],
  'store/mini-landscape-1080x360.png': [1080, 360, art(1080, 360, { x: 850, y: 180, s: 2.25, wx: 60, wy: 60, ws: 1.05 })],
};

// Android: same geometry as vector drawables. The adaptive icon's safe zone is a 66dp circle.
const vd = (size, vb, paths, extra = '') => `<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by branding/generate.js -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="${size}dp"
    android:height="${size}dp"
    android:viewportWidth="${vb}"
    android:viewportHeight="${vb}"${extra}>
${paths}</vector>
`;
const vmark = (vb, k, col) => `    <group
        android:translateX="${vb / 2}"
        android:translateY="${vb / 2}"
        android:scaleX="${k}"
        android:scaleY="${k}">
        <path
            android:pathData="${markPath}"
            android:strokeWidth="${W}"
            android:strokeLineJoin="round"
            android:strokeColor="${col}" />
    </group>
`;
const res = path.join(__dirname, '../app/src/xr/res');
const android = {
  'drawable/ic_launcher_background.xml': vd(108, 108, `    <path\n        android:fillColor="${YELLOW}"\n        android:pathData="M0 0h108v108h-108z" />\n`),
  'drawable/ic_launcher_foreground.xml': vd(108, 108, vmark(108, 0.64, INK)),
  'drawable/ic_mono_main.xml': vd(108, 108, vmark(108, 0.64, '#FFFFFFFF')),
  'drawable/ic_logo_color.xml': vd(1000, 1000, vmark(1000, 7, YELLOW)),
  'drawable-anydpi/ic_notification.xml': vd(24, 24, vmark(24, 0.27, '#FFFFFFFF'), '\n    android:tint="#FFFFFF"'),
};

(async () => {
  const put = (p, d) => { fs.mkdirSync(path.dirname(p), { recursive: true }); fs.writeFileSync(p, d); };
  for (const [n, d] of Object.entries(files)) put(path.join(__dirname, n), d);
  for (const [n, d] of Object.entries(android)) put(path.join(res, n), d);
  const font = fs.readFileSync(process.argv[2]).toString('base64');
  const b = await chromium.launch(), p = await b.newPage();
  for (const [n, [W, H, s]] of Object.entries(png)) {
    await p.setViewportSize({ width: W, height: H });
    await p.setContent(`<style>@font-face{font-family:Figtree;font-weight:600;src:url(data:font/woff2;base64,${font})}*{margin:0}svg{display:block;width:${W}px;height:${H}px}</style><span style="font:600 1px Figtree;position:absolute">.</span>${s}`);
    await p.evaluate(() => document.fonts.ready);
    put(path.join(__dirname, n), await p.screenshot({ omitBackground: true }));
  }
  await b.close();
})();
