"use client";

import { useEffect, useRef, type CSSProperties, type RefObject } from "react";
import type { VideoSettings } from "./VideoAdjust";

const vertex = `#version 300 es
out vec2 uv;
void main() {
  uv = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  gl_Position = vec4(uv * 2. - 1., 0., 1.);
}`;

const fragment = `#version 300 es
precision highp float;
uniform sampler2D picture;
uniform vec2 pixel;
uniform vec4 filters;
uniform bool deinterlace;
in vec2 uv;
out vec4 outColor;
void main() {
  vec3 c = texture(picture, uv).rgb;
  if (filters.z > 0. || filters.w > 0. || deinterlace) {
    vec3 a = texture(picture, uv + vec2(0., pixel.y)).rgb;
    vec3 b = texture(picture, uv - vec2(0., pixel.y)).rgb;
    if (deinterlace && mod(floor(uv.y / pixel.y), 2.) > .5) c = (a + b) * .5;
    if (filters.z > 0. || filters.w > 0.) {
      vec3 neighbors = (a + b + texture(picture, uv + vec2(pixel.x, 0.)).rgb
        + texture(picture, uv - vec2(pixel.x, 0.)).rgb) * .25;
      c = mix(c, neighbors, filters.w) + (c - neighbors) * filters.z;
    }
  }
  c += vec3(filters.y, 0., -filters.y) * .14;
  outColor = vec4(pow(clamp(c, 0., 1.), vec3(1. / filters.x)), 1.);
}`;

function compile(gl: WebGL2RenderingContext, kind: number, source: string) {
  const shader = gl.createShader(kind);
  if (!shader) throw new Error("Shader indisponível");
  gl.shaderSource(shader, source);
  gl.compileShader(shader);
  if (gl.getShaderParameter(shader, gl.COMPILE_STATUS)) return shader;
  gl.deleteShader(shader);
  throw new Error("Shader não compilado");
}

type Inputs = {
  video: RefObject<HTMLVideoElement | null>; canvas: RefObject<HTMLCanvasElement | null>;
  advanced: boolean; style: CSSProperties; settings: VideoSettings; ready: (shown: boolean) => void;
};

export function VideoFilterCanvas({ video, canvas, advanced, style, settings, ready }: Inputs) {
  const target = useRef<HTMLCanvasElement>(null);
  const settingsRef = useRef(settings);
  useEffect(() => { settingsRef.current = settings; }, [settings]);

  useEffect(() => {
    const display = target.current;
    const source = advanced ? canvas.current : video.current;
    if (!display || !source) return;
    let raf = 0;
    let visible = false;
    let oldTime: number | string | undefined;
    let oldSettings: VideoSettings | undefined;
    const gl = display.getContext("webgl2", { alpha: false, antialias: false });
    const contextLost = (event: Event) => {
      event.preventDefault();
      cancelAnimationFrame(raf);
      ready(false);
    };
    display.addEventListener("webglcontextlost", contextLost);
    let clean = () => {};
    if (gl) {
      const texture = gl.createTexture();
      const program = gl.createProgram();
      clean = () => { gl.deleteTexture(texture); gl.deleteProgram(program); };
      try {
        if (!texture || !program) throw new Error("Renderização indisponível");
        const v = compile(gl, gl.VERTEX_SHADER, vertex);
        try {
          const f = compile(gl, gl.FRAGMENT_SHADER, fragment);
          try {
            gl.attachShader(program, v);
            gl.attachShader(program, f);
            gl.linkProgram(program);
            if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error("Renderização indisponível");
          } finally { gl.deleteShader(f); }
        } finally { gl.deleteShader(v); }
        gl.useProgram(program);
        gl.bindTexture(gl.TEXTURE_2D, texture);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
        gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
        const pixel = gl.getUniformLocation(program, "pixel");
        const filter = gl.getUniformLocation(program, "filters");
        const deinterlace = gl.getUniformLocation(program, "deinterlace");
        let sized = false;
        const render = () => {
          const isVideo = source instanceof HTMLVideoElement;
          const time = isVideo ? source.currentTime : source.dataset.frames;
          const w = isVideo ? source.videoWidth : source.width;
          const h = isVideo ? source.videoHeight : source.height;
          const look = settingsRef.current;
          if (w && h && (isVideo ? source.readyState >= 2 : Number(time) > 0) && (oldTime !== time || oldSettings !== look || !sized)) {
            try {
              if (!sized || display.width !== w || display.height !== h) {
                display.width = w;
                display.height = h;
                gl.viewport(0, 0, w, h);
                gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
                sized = true;
              } else if (time !== oldTime) {
                gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, gl.RGBA, gl.UNSIGNED_BYTE, source);
              }
              gl.uniform2f(pixel, 1 / w, 1 / h);
              gl.uniform4f(filter, look.gamma, look.temperature, look.sharpness, look.noise);
              gl.uniform1i(deinterlace, Number(look.deinterlace));
              gl.drawArrays(gl.TRIANGLES, 0, 3);
              if (!visible) { visible = true; ready(true); }
              oldTime = time;
              oldSettings = look;
            } catch { ready(false); return; }
          }
          raf = requestAnimationFrame(render);
        };
        raf = requestAnimationFrame(render);
      } catch { raf = requestAnimationFrame(() => ready(false)); }
    } else raf = requestAnimationFrame(() => ready(false));
    return () => {
      cancelAnimationFrame(raf);
      display.removeEventListener("webglcontextlost", contextLost);
      clean();
    };
  }, [advanced, canvas, video, ready]);

  return <canvas aria-hidden="true" className="slt-video-filter" ref={target} style={style} />;
}
