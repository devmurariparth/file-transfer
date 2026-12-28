/* Deterministic 5-Stage Bubble Share State Machine + 3s Hover Watchdog
 * States: IDLE -> LIFTED -> EDGE_HOVER -> TRANSFERRING -> COMPLETED (CANCELLED / ERROR auto-reset -> IDLE)
 */
'use strict';

export const BUBBLE_STATES = Object.freeze({
  IDLE: 'IDLE',
  LIFTED: 'LIFTED',
  EDGE_HOVER: 'EDGE_HOVER',
  TRANSFERRING: 'TRANSFERRING',
  COMPLETED: 'COMPLETED',
  CANCELLED: 'CANCELLED',
  ERROR: 'ERROR'
});

export const HOVER_EDGE_RATIO = 0.16;      // Enter EDGE_HOVER within 16% of left or right edge
export const CANCEL_EDGE_RATIO = 0.22;     // Pull-back cancel hysteresis: >22% from edge returns to LIFTED
export const LONG_PRESS_MS = 220;          // Long-press before LIFTED so vertical scroll never breaks
export const LONG_PRESS_MOVE_PX = 10;      // Max movement allowed during 220ms long-press
export const HOVER_HEARTBEAT_MS = 1000;    // Sender heartbeat interval during EDGE_HOVER
export const HOVER_WATCHDOG_MS = 3000;     // Receiver auto-dismiss timeout if sender disconnects/drops
export const MAX_SIGNAL_BYTES = 15 * 1024; // Cloudflare Worker strict <15KB signaling cap
export const MAX_PREVIEW_BYTES = 12 * 1024;// Target <12KB WebP/JPEG thumbnail data URL

const ALLOWED_TRANSITIONS = Object.freeze({
  IDLE: new Set(['LIFTED', 'EDGE_HOVER', 'TRANSFERRING', 'ERROR']),
  LIFTED: new Set(['EDGE_HOVER', 'CANCELLED', 'IDLE', 'ERROR']),
  EDGE_HOVER: new Set(['LIFTED', 'TRANSFERRING', 'CANCELLED', 'ERROR', 'IDLE']),
  TRANSFERRING: new Set(['COMPLETED', 'CANCELLED', 'ERROR', 'IDLE']),
  COMPLETED: new Set(['IDLE', 'LIFTED', 'EDGE_HOVER', 'TRANSFERRING']),
  CANCELLED: new Set(['IDLE', 'LIFTED', 'EDGE_HOVER']),
  ERROR: new Set(['IDLE', 'LIFTED', 'EDGE_HOVER'])
});

export function detectEdgeZone(clientX, viewportWidth, currentEdge = null) {
  const w = Number(viewportWidth) || 0;
  if (w <= 0) return null;
  const enter = w * HOVER_EDGE_RATIO;
  const exit = w * CANCEL_EDGE_RATIO;

  if (currentEdge === 'left') {
    if (clientX > exit) return null;
    return 'left';
  }
  if (currentEdge === 'right') {
    if (clientX < w - exit) return null;
    return 'right';
  }
  if (clientX <= enter) return 'left';
  if (clientX >= w - enter) return 'right';
  return null;
}

export class BubbleStateMachine {
  constructor({
    onStateChange = null,
    watchdogMs = HOVER_WATCHDOG_MS,
    cancelResetMs = 250,
    errorResetMs = 1800
  } = {}) {
    this.state = BUBBLE_STATES.IDLE;
    this.transferId = null;
    this.onStateChange = onStateChange;
    this.watchdogMs = watchdogMs;
    this.cancelResetMs = cancelResetMs;
    this.errorResetMs = errorResetMs;
    this._watchdogTimer = null;
    this._resetTimer = null;
  }

  transition(nextState, meta = {}) {
    if (!ALLOWED_TRANSITIONS[this.state]) return false;
    if (this.state === nextState) {
      if (nextState === BUBBLE_STATES.EDGE_HOVER) {
        this.kickWatchdog(meta.transferId || this.transferId);
      }
      return true;
    }
    if (!ALLOWED_TRANSITIONS[this.state].has(nextState)) {
      return false;
    }

    const prev = this.state;
    this.state = nextState;
    if (meta.transferId !== undefined) {
      this.transferId = meta.transferId || null;
    }
    if (nextState === BUBBLE_STATES.IDLE) {
      this.transferId = null;
    }

    this._clearTimers();
    if (nextState === BUBBLE_STATES.EDGE_HOVER && meta.armWatchdog) {
      this._armWatchdog();
    } else if (nextState === BUBBLE_STATES.CANCELLED) {
      this._resetTimer = setTimeout(() => {
        if (this.state === BUBBLE_STATES.CANCELLED) {
          this.transition(BUBBLE_STATES.IDLE, { reason: 'cancel-auto-reset' });
        }
      }, this.cancelResetMs);
    } else if (nextState === BUBBLE_STATES.ERROR) {
      this._resetTimer = setTimeout(() => {
        if (this.state === BUBBLE_STATES.ERROR) {
          this.transition(BUBBLE_STATES.IDLE, { reason: 'error-auto-reset' });
        }
      }, this.errorResetMs);
    }

    if (typeof this.onStateChange === 'function') {
      this.onStateChange(nextState, prev, meta);
    }
    return true;
  }

  kickWatchdog(transferId = null) {
    if (this.state !== BUBBLE_STATES.EDGE_HOVER) return false;
    if (transferId && this.transferId && transferId !== this.transferId) return false;
    this._clearWatchdog();
    this._armWatchdog();
    return true;
  }

  _armWatchdog() {
    this._clearWatchdog();
    this._watchdogTimer = setTimeout(() => {
      if (this.state === BUBBLE_STATES.EDGE_HOVER) {
        this.transition(BUBBLE_STATES.CANCELLED, {
          reason: 'hover-watchdog-timeout',
          transferId: this.transferId
        });
      }
    }, this.watchdogMs);
    if (this._watchdogTimer && typeof this._watchdogTimer.unref === 'function') {
      this._watchdogTimer.unref();
    }
  }

  _clearWatchdog() {
    if (this._watchdogTimer) {
      clearTimeout(this._watchdogTimer);
      this._watchdogTimer = null;
    }
  }

  _clearTimers() {
    this._clearWatchdog();
    if (this._resetTimer) {
      clearTimeout(this._resetTimer);
      this._resetTimer = null;
    }
  }

  reset() {
    this._clearTimers();
    const prev = this.state;
    this.state = BUBBLE_STATES.IDLE;
    this.transferId = null;
    if (prev !== BUBBLE_STATES.IDLE && typeof this.onStateChange === 'function') {
      this.onStateChange(BUBBLE_STATES.IDLE, prev, { reason: 'manual-reset' });
    }
  }

  destroy() {
    this._clearTimers();
    this.onStateChange = null;
  }
}
