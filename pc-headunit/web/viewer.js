"use strict";

const display = document.querySelector("#display");
const ctx = display.getContext("2d");
const status = document.querySelector("#status");
const controls = document.querySelector("#controls");
const pointer = crypto.randomUUID();
let sequence = "0";
let pending = Promise.resolve();
let installed = false;
let active = null;
let lastMove = 0;
let movePending = false;
let lastFrameAt = 0;

async function updateFrame() {
  try {
    const response = await fetch("/frame?" + sequence);
    if (!response.ok) throw new Error("frame");
    if (response.status === 200) {
      const image = await createImageBitmap(await response.blob());
      if (display.width !== image.width || display.height !== image.height) {
        display.width = image.width;
        display.height = image.height;
      }
      ctx.drawImage(image, 0, 0);
      image.close();
      sequence = response.headers.get("X-Frame-Sequence");
      lastFrameAt = performance.now();
      status.textContent = "Видео";
    } else if (sequence !== "0" && performance.now() - lastFrameAt > 3000) {
      status.textContent = "Ожидание нового кадра";
    }
    if (!installed) await installButtons();
  } catch {
    status.textContent = "Стенд недоступен";
    // A restarted emulator starts the frame counter from zero.
    sequence = "0";
    installed = false;
  } finally {
    setTimeout(updateFrame, 50);
  }
}

async function installButtons() {
  const response = await fetch("/buttons");
  if (!response.ok) throw new Error("buttons");
  const labels = await response.json();
  controls.replaceChildren(...labels.map((label, key) => {
    const button = document.createElement("button");
    button.textContent = label;
    button.addEventListener("click", () => send({key}));
    return button;
  }));
  installed = true;
}

function send(event) {
  pending = pending.then(() => fetch("/control", {
    method: "POST",
    headers: {"Content-Type": "application/json"},
    body: JSON.stringify(event),
    keepalive: true
  })).catch(() => { status.textContent = "Управление недоступно"; });
  return pending;
}

function point(event) {
  const rect = display.getBoundingClientRect();
  const clamp = value => Math.max(0, Math.min(1, value));
  return {x: clamp((event.clientX - rect.left) / rect.width),
          y: clamp((event.clientY - rect.top) / rect.height)};
}

display.addEventListener("pointerdown", event => {
  if (active || event.button !== 0 || sequence === "0") return;
  event.preventDefault();
  active = {id: event.pointerId, ...point(event)};
  display.setPointerCapture(event.pointerId);
  send({action: 0, pointer, x: active.x, y: active.y});
});

display.addEventListener("pointermove", event => {
  if (!active || active.id !== event.pointerId) return;
  Object.assign(active, point(event));
  if (movePending || performance.now() - lastMove < 25) return;
  lastMove = performance.now();
  movePending = true;
  send({action: 2, pointer, x: active.x, y: active.y}).finally(() => { movePending = false; });
});

function release(event) {
  if (!active || (event && active.id !== event.pointerId)) return;
  const position = event?.type === "pointerup" ? point(event) : active;
  active = null;
  send({action: 1, pointer, x: position.x, y: position.y});
}

for (const name of ["pointerup", "pointercancel", "lostpointercapture"]) {
  display.addEventListener(name, release);
}
window.addEventListener("pagehide", () => release());
updateFrame();
