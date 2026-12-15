import { particleCount } from './effects';
import { rng } from './art';

export type SceneKind = 'rain' | 'petals' | 'clouds';

interface Drop { x: number; y: number; len: number; speed: number; alpha: number }
interface Petal { x: number; y: number; size: number; rot: number; spin: number; vx: number; vy: number; phase: number; alpha: number; life: number }

/** Frames per second by effect: rain is fast, petals and clouds drift slowly and look the same at a lower rate. Every frame repaints the whole backdrop, so this is the main cost. */
const FPS: Record<SceneKind, number> = { rain: 20, petals: 14, clouds: 10 };
/** The canvas is drawn at half size and scaled up by the browser: a quarter of the pixels to fill, and soft rain, petals and clouds do not need more. */
const RES = 0.4;
export const CAPS = { rain: 90, petals: 30, burst: 40, petalsTotal: 70 };

/** One animated backdrop layer on a canvas. Cheap on purpose: 30 frames a second at most, device pixel ratio 1, a capped number of particles. */
export class Scene {
  private ctx: CanvasRenderingContext2D;
  private rand = rng(7);
  private drops: Drop[] = [];
  private petals: Petal[] = [];
  private sprites: HTMLCanvasElement[] = [];
  private raf = 0;
  private last = 0;
  private t = 0;
  w = 0;
  h = 0;

  constructor(private canvas: HTMLCanvasElement, private kind: SceneKind, private level: () => number, private colors: () => { a: string; b: string }, private scrollY: () => number) {
    this.ctx = canvas.getContext('2d')!;
    this.resize();
    if (kind === 'clouds') this.makeSprites();
    (window as unknown as { __peernexusFx: { frames: number } }).__peernexusFx ??= { frames: 0 };
  }

  resize() {
    this.w = Math.max(1, Math.floor(this.canvas.clientWidth));
    this.h = Math.max(1, Math.floor(this.canvas.clientHeight));
    this.canvas.width = Math.max(1, Math.floor(this.w * RES));
    this.canvas.height = Math.max(1, Math.floor(this.h * RES));
    this.ctx.setTransform(RES, 0, 0, RES, 0, 0);
  }

  /** Draw one frame at a fixed time: the still picture used for screenshots, reduced motion and slider 0. */
  drawStill() {
    this.t = 3.7;
    this.fill();
    this.render(0);
  }

  start() {
    if (this.raf) return;
    this.last = 0;
    const tick = (now: number) => {
      this.raf = requestAnimationFrame(tick);
      if (now - this.last < 1000 / FPS[this.kind] - 4) return;
      const dt = this.last ? Math.min(0.2, (now - this.last) / 1000) : 1 / FPS[this.kind];
      this.last = now;
      this.t += dt;
      this.fill();
      this.render(dt);
      (window as unknown as { __peernexusFx: { frames: number } }).__peernexusFx.frames++;
    };
    this.raf = requestAnimationFrame(tick);
  }

  stop() {
    cancelAnimationFrame(this.raf);
    this.raf = 0;
  }

  /** A burst of petals from a point (a download finished). */
  burst(x: number, y: number) {
    const room = CAPS.petalsTotal - this.petals.length;
    for (let i = 0; i < Math.min(CAPS.burst, room); i++) {
      const angle = -Math.PI / 2 + (this.rand() - 0.5) * 2.4;
      const speed = 160 + this.rand() * 260;
      this.petals.push({ x, y, size: 5 + this.rand() * 6, rot: this.rand() * 6, spin: (this.rand() - 0.5) * 6, vx: Math.cos(angle) * speed, vy: Math.sin(angle) * speed, phase: this.rand() * 6, alpha: 0.95, life: 2.6 });
    }
  }

  private fill() {
    const target = this.kind === 'rain' ? particleCount(this.level(), CAPS.rain) : this.kind === 'petals' ? particleCount(this.level(), CAPS.petals) : 0;
    if (this.kind === 'rain') {
      while (this.drops.length < target) this.drops.push({ x: this.rand() * this.w, y: this.rand() * this.h, len: 10 + this.rand() * 22, speed: 520 + this.rand() * 420, alpha: 0.15 + this.rand() * 0.35 });
      this.drops.length = Math.min(this.drops.length, target);
    } else if (this.kind === 'petals') {
      const ambient = this.petals.filter((p) => p.life < 0).length;
      for (let i = ambient; i < target; i++) this.petals.push({ x: this.rand() * this.w, y: this.rand() * this.h, size: 4 + this.rand() * 6, rot: this.rand() * 6, spin: (this.rand() - 0.5) * 1.6, vx: 14 + this.rand() * 22, vy: 22 + this.rand() * 30, phase: this.rand() * 6, alpha: 0.35 + this.rand() * 0.45, life: -1 });
      if (ambient > target) {
        let extra = ambient - target;
        this.petals = this.petals.filter((p) => !(p.life < 0 && extra-- > 0));
      }
    }
  }

  private render(dt: number) {
    const { ctx, w, h } = this;
    ctx.clearRect(0, 0, w, h);
    if (this.kind === 'rain') this.drawRain(dt);
    else if (this.kind === 'petals') this.drawPetals(dt);
    else this.drawClouds();
  }

  private drawRain(dt: number) {
    const { ctx } = this;
    const { a, b } = this.colors();
    ctx.lineWidth = 1;
    for (const [i, color] of [a, b].entries()) {
      ctx.strokeStyle = color;
      ctx.beginPath();
      for (const d of this.drops) {
        if (d.speed % 2 > 1 !== (i === 1)) continue;
        d.y += d.speed * dt;
        d.x -= d.speed * dt * 0.12;
        if (d.y > this.h) { d.y = -d.len; d.x = this.rand() * (this.w + 120); }
        ctx.moveTo(d.x, d.y);
        ctx.lineTo(d.x + d.len * 0.12, d.y - d.len);
      }
      ctx.globalAlpha = i === 0 ? 0.42 : 0.28;
      ctx.stroke();
    }
    ctx.globalAlpha = 1;
  }

  private drawPetals(dt: number) {
    const { ctx } = this;
    const { a, b } = this.colors();
    this.petals = this.petals.filter((p) => p.life < 0 || p.life > 0);
    for (const p of this.petals) {
      if (p.life >= 0) {
        p.life -= dt;
        p.vy += 260 * dt;
        p.vx *= 0.985;
        p.alpha = Math.max(0, Math.min(0.95, p.life / 1.2));
        if (p.life <= 0) p.life = 0.0001, p.alpha = 0;
      }
      p.phase += dt * 1.6;
      p.x += (p.vx + Math.sin(p.phase) * 14) * dt;
      p.y += p.vy * dt;
      p.rot += p.spin * dt;
      if (p.life < 0 && (p.y > this.h + 20 || p.x > this.w + 20)) { p.y = -16; p.x = this.rand() * this.w - 40; }
      ctx.save();
      ctx.translate(p.x, p.y);
      ctx.rotate(p.rot);
      ctx.globalAlpha = p.alpha;
      ctx.fillStyle = p.size > 7 ? b : a;
      ctx.beginPath();
      ctx.moveTo(0, -p.size);
      ctx.quadraticCurveTo(p.size * 0.95, -p.size * 0.25, 0, p.size);
      ctx.quadraticCurveTo(-p.size * 0.95, -p.size * 0.25, 0, -p.size);
      ctx.fill();
      ctx.restore();
    }
    this.petals = this.petals.filter((p) => !(p.life >= 0 && p.life <= 0.0001));
    ctx.globalAlpha = 1;
  }

  private makeSprites() {
    const rand = rng(21);
    for (let n = 0; n < 4; n++) {
      const c = document.createElement('canvas');
      c.width = 420;
      c.height = 150;
      const g = c.getContext('2d')!;
      for (let i = 0; i < 9; i++) {
        const x = 70 + i * 36 + rand() * 20;
        const y = 85 - Math.sin((i / 8) * Math.PI) * 28 + rand() * 14;
        const r = 36 + rand() * 30;
        const grad = g.createRadialGradient(x, y, 0, x, y, r);
        grad.addColorStop(0, 'rgba(255,255,255,0.95)');
        grad.addColorStop(0.55, 'rgba(255,255,255,0.45)');
        grad.addColorStop(1, 'rgba(255,255,255,0)');
        g.fillStyle = grad;
        g.fillRect(x - r, y - r, r * 2, r * 2);
      }
      this.sprites.push(c);
    }
  }

  private drawClouds() {
    const { ctx, w, h } = this;
    const layers = [
      { speed: 5, par: 0.04, y: 0.1, scale: 1.5, alpha: 0.55, n: 3 },
      { speed: 9, par: 0.09, y: 0.3, scale: 1.1, alpha: 0.75, n: 4 },
      { speed: 15, par: 0.16, y: 0.52, scale: 0.8, alpha: 0.9, n: 4 }
    ];
    const scroll = this.scrollY();
    layers.forEach((layer, li) => {
      ctx.globalAlpha = layer.alpha;
      const sw = 420 * layer.scale;
      const span = w + sw * 2;
      for (let i = 0; i < layer.n; i++) {
        const sprite = this.sprites[(i + li) % this.sprites.length];
        const base = (i / layer.n) * span;
        const x = ((base + this.t * layer.speed) % span) - sw;
        const y = layer.y * h - scroll * layer.par + ((i * 53) % 70);
        ctx.drawImage(sprite, x, y, sw, 150 * layer.scale);
      }
    });
    ctx.globalAlpha = 1;
  }
}
