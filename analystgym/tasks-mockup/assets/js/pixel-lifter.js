/* ============================================================
   pixel-lifter.js — пиксельный аналитик со штангой на главной.

   Сложность задач на сайте показана весом: лёгкая — один блин,
   средняя — два, сложная — три. Картинка рисуется кодом на мелкой
   сетке и увеличивается без сглаживания, поэтому весит килобайты,
   чёткая на любом экране и меняется вместе с выбранным уровнем.

   PixelLifter(canvas) -> { set(1..3), lift(), redraw() }
   Иконки assets/images/weight-1..3.png сделаны той же функцией pxBar.
   ============================================================ */

(function () {
  const PX = {
    k: '#141516',
    s: '#f4b98f',
    S: '#d98d63',
    h: '#4a2f25',
    H: '#6b4636',
    a: '#ffb627',
    A: '#d98a10',
    w: '#ffffff',
    W: '#cfd4d0',
    l: '#c4ec4a',
    L: '#93bd22',
    p: '#4457b8',
    P: '#2f3d8c',
    r: '#ff7a62',
    m: '#8e2f28',
    g: '#a4aaae',
    G: '#6f767b',
    b: '#5cc0ff',
    plate: [
      ['#a6dc2e', '#dcff86', '#74a512'],
      ['#ffb627', '#ffe08c', '#d38407'],
      ['#ff5f45', '#ffa792', '#c73722'],
    ],
  };
  const HEAD = [
    '....kkkkkkkk....',
    '..kkhHHHHHhhkk..',
    '.khHHHHhhhhhhhk.',
    '.khhhhhhhhhhhhk.',
    '.kaaaaaaaaaaAAk.',
    '.kaaaaaaaaaAAAk.',
    '.kssssssssssSSk.',
    'kskkkkkskkkkkSSk',
    'kskwwwkkkwwwkSSk',
    'kskwwwksKwwwkSSk',
    'kskkkkkskkkkkSSk',
    '.kssssssssssSSk.',
    '.kssssssssssSSk.',
    '..kssssssssSSk..',
    '...kkkkkkkkkk...',
  ];
  const BODY = [
    '..kkllllllllkk..',
    '.kllllllllllLLk.',
    'kllllllllllllLLk',
    'kllwwwwwwllllLLk',
    'kllwkkkkwllllLLk',
    'kllwwwwwwllllLLk',
    'kllwkkkwwllllLLk',
    'kllwwwwwwllllLLk',
    '.klllllllllLLLk.',
    '.klllllllllLLLk.',
    '.kppppppppppPPk.',
    '.kppppppppppPPk.',
  ];
  function pxRect(g, c, x, y, w, h) {
    g.fillStyle = c;
    g.fillRect(Math.round(x), Math.round(y), w, h);
  }
  function pxSprite(g, rows, x, y) {
    rows.forEach((r, j) => {
      for (let i = 0; i < r.length; i++) {
        const c = PX[r[i].toLowerCase() === r[i] || PX[r[i]] ? r[i] : r[i].toLowerCase()];
        if (c) pxRect(g, c, x + i, y + j, 1, 1);
      }
    });
  }
  // штанга с центром в (cx,cy): half: половина рукояти, off[i]: 0 блин на месте, 1 снят
  function pxBar(g, cx, cy, half, off, bend, hs, pw = 5, tilt = 0) {
    const yy = (x) => cy + bend * (x / half) ** 2 + (tilt * x) / half,
      E = half + 3 + 3 * (pw + 1) + 2;
    for (let x = -E; x <= E; x++) {
      const y = yy(x);
      pxRect(g, PX.k, cx + x, y - 2, 1, 5);
      if (Math.abs(x) < E) {
        pxRect(g, PX.g, cx + x, y - 1, 1, 2);
        pxRect(g, PX.G, cx + x, y + 1, 1, 1);
        if (Math.abs(x) < half * 0.55 && x & 1) pxRect(g, PX.G, cx + x, y, 1, 1);
      }
    }
    for (const d of [-1, 1])
      for (let i = 0; i < 3; i++) {
        const o = off[i];
        if (o > 0.96) continue;
        const h = hs[i],
          X = half + 3 + i * (pw + 1) + Math.floor(pw / 2) + o * 46,
          x0 = cx + d * X - Math.floor(pw / 2),
          y0 = yy(d * (half + 3 + i * (pw + 1))) - h / 2 - o * o * 16,
          [c, hi, lo] = PX.plate[i];
        pxRect(g, PX.k, x0 - 1, y0 + 1, pw + 2, h - 2);
        pxRect(g, PX.k, x0, y0, pw, h);
        pxRect(g, c, x0, y0 + 1, pw, h - 2);
        pxRect(g, hi, x0, y0 + 2, 1, h - 5);
        pxRect(g, hi, x0, y0 + 1, pw - 1, 1);
        pxRect(g, lo, x0 + pw - 1, y0 + 2, 1, h - 3);
        pxRect(g, lo, x0 + 1, y0 + h - 2, pw - 1, 1);
        if (pw > 5) {
          pxRect(g, hi, x0 + 2, y0 + 4, 1, 3);
        }
      }
    for (const d of [-1, 1]) pxRect(g, PX.k, cx + d * (half + 1) - 1, yy(d * half) - 4, 3, 9);
  }
  function lifter(cv) {
    const calm = matchMedia('(prefers-reduced-motion:reduce)').matches,
      L = [0, 1, 2],
      out = cv.getContext('2d'),
      lo = document.createElement('canvas'),
      g = lo.getContext('2d');
    const VW = 100,
      VH = 84;
    let W = VW,
      H = VH,
      sc = 1;
    const spr = (x, k, c) => ({
      x,
      v: 0,
      t: x,
      s(d) {
        this.v += ((this.t - this.x) * k - this.v * c) * d;
        this.x += this.v * d;
      },
    });
    const off = L.map(() => spr(1, 150, 15)),
      bend = spr(0, 190, 9),
      lean = spr(0, 80, 11),
      tilt = spr(0, 120, 9);
    let lv = 1,
      t = 0,
      ph = 0,
      y = 0,
      vy = 0,
      last = 0,
      acc = 1,
      raf = 0,
      vis = false,
      mx = 0,
      my = 0,
      blink = 2,
      bits = [],
      sq = 0;
    const size = () => {
      const d = Math.min(devicePixelRatio || 1, 3),
        w = cv.clientWidth,
        h = cv.clientHeight;
      if (!w || !h) return;
      cv.width = w * d;
      cv.height = h * d;
      sc = Math.max(1, Math.floor(Math.min(cv.width / VW, cv.height / VH)));
      W = lo.width = Math.ceil(cv.width / sc);
      H = lo.height = Math.ceil(cv.height / sc);
    };
    const limb = (pts, c, shade) => {
      const P = [];
      for (let i = 1; i < pts.length; i++) {
        const [a, b] = pts[i - 1],
          [p, q] = pts[i],
          n = Math.ceil(Math.max(Math.abs(p - a), Math.abs(q - b))) || 1;
        for (let j = 0; j <= n; j++) P.push([Math.round(a + ((p - a) * j) / n), Math.round(b + ((q - b) * j) / n)]);
      }
      for (const [x, yy] of P) pxRect(g, PX.k, x - 2, yy - 2, 6, 6);
      for (const [x, yy] of P) {
        pxRect(g, c, x - 1, yy - 1, 4, 4);
      }
      for (const [x, yy] of P) pxRect(g, shade, x + 2, yy, 1, 2);
    };
    const elbow = (a, b, l, s) => {
      const dx = b[0] - a[0],
        dy = b[1] - a[1],
        D = Math.hypot(dx, dy) || 1,
        h = Math.sqrt(Math.max(0, l * l - (D * D) / 4));
      return [a, [(a[0] + b[0]) / 2 + ((s * dy) / D) * h, (a[1] + b[1]) / 2 - ((s * dx) / D) * h], b];
    };
    const puff = (x, yy, n) => {
      for (let i = 0; i < n; i++)
        bits.push({
          x: x + (Math.random() - 0.5) * 10,
          y: yy,
          vx: (Math.random() - 0.5) * 34,
          vy: -6 - Math.random() * 16,
          a: 0.35 + Math.random() * 0.4,
          z: Math.random() < 0.4 ? 2 : 1,
        });
    };
    const draw = () => {
      g.clearRect(0, 0, W, H);
      const cx = Math.floor(W / 2),
        fl = H - 5,
        dk = document.documentElement.dataset.theme !== 'light',
        hard = lv === 3;
      // помост
      const f = dk ? '#3b4044' : '#d4dacb',
        f2 = dk ? '#33383b' : '#dfe4d8';
      pxRect(g, f, 0, fl, W, 1);
      for (let x = (cx % 8) - 8; x < W; x += 8) pxRect(g, f2, x, fl + 2, 4, 1);
      const o = off.map((s) => Math.max(0, s.x));
      {
        const c = (1 - Math.cos(ph)) / 2,
          up = calm ? 1 : hard ? 0.45 + 0.12 * Math.sin(ph) : lv === 2 ? c ** 0.8 : c ** 0.55,
          shake = hard && !calm ? Math.round(Math.sin(t * 46) * 0.6) : 0;
        const kn = Math.max(0, (hard ? 5 : (1 - up) * (lv === 2 ? 5 : 3)) + sq),
          hip = fl - 15 + kn - y,
          bx = Math.round(cx + lean.x + shake),
          ty = Math.round(hip - 10),
          hy = ty - 14,
          barY = Math.round(hy - 4 - up * 12);
        const sw = 20 + lv * 3 - y * 0.5;
        pxRect(g, dk ? '#1b1e20' : '#c2c9b8', cx - sw, fl - 1, sw * 2, 2);
        const fw = hard ? 12 : 8;
        for (const d of [-1, 1]) {
          const fx = cx + d * fw - (d < 0 ? 1 : 0),
            fy = fl - 4 - Math.max(0, y - 1);
          limb(elbow([bx + d * 4 - (d < 0 ? 1 : 0), hip + 1], [fx, fy], 7.5, -d), PX.p, PX.P);
          pxRect(g, PX.k, fx - 3 + (d > 0 ? 0 : -2), fy, 9, 5);
          pxRect(g, PX.w, fx - 2 + (d > 0 ? 0 : -2), fy + 1, 7, 2);
          pxRect(g, PX.r, fx - 2 + (d > 0 ? 0 : -2), fy + 3, 7, 1);
        }
        const hx = 21,
          sh = ty + 3;
        for (const d of [-1, 1])
          limb(
            elbow(
              [bx + d * 8 - (d < 0 ? 1 : 0), sh],
              [cx + d * hx + Math.round(lean.x * 1.2) - (d < 0 ? 1 : 0), barY + 1],
              Math.max(13, Math.hypot(hx - 8, barY - sh) / 1.98),
              -d,
            ),
            PX.s,
            PX.S,
          );
        pxSprite(g, BODY, bx - 8, ty);
        pxSprite(g, HEAD, bx - 8, hy);
        // глаза, брови, рот
        const ex = Math.round(mx),
          ey = my > 0.4 ? 1 : 0,
          X = bx - 8;
        if (blink < 0.12 && !hard) {
          pxRect(g, PX.s, X + 3, hy + 8, 3, 1);
          pxRect(g, PX.s, X + 9, hy + 8, 3, 1);
        } else for (const q of [4, 10]) pxRect(g, PX.k, X + q + ex, hy + 8 + ey, 1, hard ? 1 : 2 - ey);
        if (hard) {
          pxRect(g, PX.k, X + 3, hy + 6, 2, 1);
          pxRect(g, PX.k, X + 10, hy + 6, 2, 1);
          pxRect(g, PX.k, X + 4, hy + 11, 7, 3);
          pxRect(g, PX.w, X + 5, hy + 12, 5, 1);
          pxRect(g, PX.k, X + 7, hy + 12, 1, 1);
          pxRect(g, PX.r, X + 2, hy + 11, 2, 2);
          pxRect(g, PX.r, X + 11, hy + 11, 2, 2);
        } else if (lv === 2) {
          pxRect(g, PX.k, X + 5, hy + 12, 5, 1);
          pxRect(g, PX.r, X + 2, hy + 11, 2, 1);
          pxRect(g, PX.r, X + 11, hy + 11, 2, 1);
        } else {
          pxRect(g, PX.k, X + 4, hy + 11, 7, 1);
          pxRect(g, PX.w, X + 5, hy + 12, 5, 1);
          pxRect(g, PX.k, X + 4, hy + 12, 1, 1);
          pxRect(g, PX.k, X + 10, hy + 12, 1, 1);
          pxRect(g, PX.k, X + 5, hy + 13, 5, 1);
        }
        const bxr = cx + Math.round(lean.x * 1.2);
        pxBar(g, bxr, barY, 25, o, bend.x, [24, 18, 12], 4, tilt.x + (hard && !calm ? Math.sin(t * 2.2) * 1.2 : 0));
        for (const d of [-1, 1]) {
          const x = bxr + d * hx - (d < 0 ? 1 : 0);
          pxRect(g, PX.k, x - 3, barY - 3, 7, 7);
          pxRect(g, PX.s, x - 2, barY - 2, 5, 5);
          pxRect(g, PX.S, x - 2, barY + 2, 5, 1);
          pxRect(g, PX.S, x, barY - 1, 1, 3);
        }
        if (hard && !calm)
          for (let i = 0; i < 4; i++) {
            const p = (t * 0.8 + i / 4) % 1,
              d = i % 2 ? 1 : -1,
              x = bx + d * (9 + p * 9),
              yy = hy + 3 - Math.sin(p * 3.14) * 7 + p * 9;
            pxRect(g, PX.b, x, yy, 1, 2);
            if (i < 2) pxRect(g, PX.b, x - 1, yy + 1, 3, 1);
          }
        if (lv === 1 && !calm)
          for (let i = 0; i < 3; i++) {
            const p = (t * 0.5 + i / 3) % 1;
            if (p < 0.5) {
              const x = cx + [-38, 36, -30][i],
                yy = [24, 18, 46][i] + H - VH,
                s = p < 0.12 || p > 0.38 ? 0 : 1,
                q = dk ? '#d3f26a' : '#8fb51f';
              pxRect(g, q, x - s, yy, 1 + 2 * s, 1);
              pxRect(g, q, x, yy - s, 1, 1 + 2 * s);
            }
          }
      }
      for (const p of bits) pxRect(g, dk ? '#e8ebe4' : '#a9b09f', p.x, p.y, p.z, p.z);
      out.imageSmoothingEnabled = false;
      out.clearRect(0, 0, cv.width, cv.height);
      out.drawImage(lo, Math.floor((cv.width - W * sc) / 2), cv.height - H * sc, W * sc, H * sc);
    };
    const step = (d) => {
      t += d;
      blink -= d;
      if (blink < 0) blink = 2 + Math.random() * 3;
      ph += d * [0, 3, 2.3, 1.7][lv];
      sq *= Math.exp(-d * 9);
      L.forEach((i) => {
        const o = off[i],
          b = o.x;
        o.s(d);
        if (o.t === 0 && b > 0.05 && o.x <= 0.05) {
          bend.v += 45;
          sq += 3;
          const cx = W / 2,
            x = 34 + i * 5,
            yy = H - 55;
          puff(cx - x, yy, 4);
          puff(cx + x, yy, 4);
        }
      });
      bend.t = [0, 1, 2.5, 5][lv];
      bend.s(d);
      lean.s(d);
      tilt.s(d);
      if (y > 0 || vy > 0) {
        vy -= 190 * d;
        y += vy * d;
        if (y <= 0) {
          y = 0;
          if (vy < -25) {
            sq = 5;
            bend.v += 40;
            puff(W / 2 - 14, H - 7, 7);
            puff(W / 2 + 14, H - 7, 7);
            vy = 0;
          } else vy = 0;
        }
      }
      for (const p of bits) {
        p.x += p.vx * d;
        p.y += p.vy * d;
        p.vy += 34 * d;
        p.a -= d;
      }
      bits = bits.filter((p) => p.a > 0);
    };
    // намеренно 15 кадров в секунду: так движется пиксельная графика
    const loop = (n) => {
      raf = 0;
      if (!vis) return;
      const d = Math.min(0.05, (n - last) / 1000 || 0.016);
      last = n;
      step(d / 2);
      step(d / 2);
      acc += d;
      if (acc >= 1 / 15) {
        acc %= 1 / 15;
        draw();
      }
      raf = requestAnimationFrame(loop);
    };
    const io = new IntersectionObserver((e) => {
      vis = e[e.length - 1].isIntersecting;
      if (vis && !raf && !calm) raf = requestAnimationFrame(loop);
    });
    io.observe(cv);
    const ro = new ResizeObserver(() => {
      size();
      draw();
    });
    ro.observe(cv);
    cv.onpointermove = (e) => {
      const r = cv.getBoundingClientRect();
      mx = ((e.clientX - r.left) / r.width - 0.5) * 2;
      my = ((e.clientY - r.top) / r.height - 0.5) * 2;
      lean.t = mx * 4;
      tilt.t = mx * 2;
    };
    cv.onpointerleave = () => {
      mx = my = 0;
      lean.t = 0;
      tilt.t = 0;
    };
    const jump = () => {
      if (!calm && y === 0) vy = 48;
    };
    cv.onclick = jump;
    size();
    return {
      set(n) {
        lv = n;
        off.forEach((o, i) => {
          o.t = i < n ? 0 : 1;
          if (calm) o.x = o.t;
        });
        if (calm) bend.x = n;
        draw();
      },
      lift: jump,
      redraw: draw,
    };
  }

  window.PixelLifter = lifter;
  window.PixelLifter.bar = pxBar;
})();
