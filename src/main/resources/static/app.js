/* ==========================================================================
   SeatLock Frontend — Real-Time Booking Engine UI
   Talks directly to Spring Boot 4.2 + PostgreSQL 18 + Redis + SSE
   ========================================================================== */

(() => {
  'use strict';

  const USER_ID = 101;
  const CHAOS_RIVAL_USER_ID = 999;

  const state = {
    events: [],
    activeCategory: 'ALL',
    activeCity: 'ALL',
    searchQuery: '',
    currentEvent: null,
    seats: [],
    selectedSeatIds: new Set(),
    activeBooking: null,
    activeIdemKey: null,
    lastHeldSeatIds: [],
    lastHeldSeatCodes: [],
    eventSource: null,
    ttlTimer: null,
    queueTimer: null,
    ttlSecondsLeft: 0,
    lockMode: 'PESSIMISTIC',
    telemetryTimer: null,
    auditEvents: [],
    replayCount: 0,
  };

  const $ = (id) => document.getElementById(id);

  function formatINR(paise) {
    const rupees = Math.round((paise || 0) / 100);
    return '₹' + rupees.toLocaleString('en-IN');
  }

  function formatDate(iso) {
    if (!iso) return 'TBA';
    return new Date(iso).toLocaleString('en-IN', {
      weekday: 'short',
      day: 'numeric',
      month: 'short',
      hour: '2-digit',
      minute: '2-digit',
    });
  }

  function formatClock(sec) {
    const s = Math.max(0, Math.floor(sec));
    const mm = String(Math.floor(s / 60)).padStart(2, '0');
    const ss = String(s % 60).padStart(2, '0');
    return `${mm}:${ss}`;
  }

  function escapeHtml(str) {
    return String(str ?? '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function showToast(msg, type = 'success') {
    const stack = $('toast-stack');
    const el = document.createElement('div');
    el.className = `toast ${type === 'error' ? 'toast-error' : type === 'info' ? 'toast-info' : ''}`;
    el.textContent = msg;
    stack.appendChild(el);
    setTimeout(() => el.remove(), 3800);
  }

  async function apiFetch(url, options = {}) {
    const { headers, ...rest } = options;
    const res = await fetch(url, {
      ...rest,
      headers: {
        'Content-Type': 'application/json',
        ...(headers || {}),
      },
    });
    const text = await res.text();
    let data = null;
    try {
      data = text ? JSON.parse(text) : null;
    } catch {
      data = { detail: text };
    }
    return { ok: res.ok, status: res.status, data };
  }

  /* ========================================================================
     Catalog & Homepage
     ======================================================================== */
  async function loadEvents() {
    const { ok, data } = await apiFetch('/api/events');
    if (!ok || !Array.isArray(data)) {
      showToast('Failed to load live shows.', 'error');
      return;
    }
    state.events = data;
    renderHeroStatsAndSpotlight();
    renderShowsGrid();
  }

  function renderHeroStatsAndSpotlight() {
    const totalSeatsOpen = state.events.reduce((acc, e) => acc + (e.availableSeats || 0), 0);
    $('stat-shows').textContent = state.events.length;
    $('stat-seats').textContent = totalSeatsOpen;

    const featured = state.events[0];
    if (!featured) return;
    $('spotlight-img').src = featured.posterUrl || '/images/concert.jpg';
    $('spotlight-img').alt = featured.name;
    $('spotlight-badge').textContent = featured.badge || 'FEATURED';
    $('spotlight-meta').textContent = `${featured.category} · ${featured.city.toUpperCase()}`;
    $('spotlight-title').textContent = featured.name;
    $('spotlight-venue').textContent = `${featured.venue} · ${formatDate(featured.startsAt)}`;
    $('spotlight-price').textContent = `From ${formatINR(featured.minPriceCents)}`;
    $('spotlight-open-btn').onclick = () => openBookingStudio(featured.id);
  }

  function renderShowsGrid() {
    const q = state.searchQuery.trim().toLowerCase();
    const filtered = state.events.filter((ev) => {
      if (state.activeCategory !== 'ALL' && ev.category !== state.activeCategory) return false;
      if (state.activeCity !== 'ALL' && ev.city !== state.activeCity) return false;
      if (q && !`${ev.name} ${ev.venue} ${ev.city} ${ev.category} ${ev.description}`.toLowerCase().includes(q)) return false;
      return true;
    });

    $('catalog-count').textContent = `${filtered.length} ${filtered.length === 1 ? 'show' : 'shows'}`;
    const grid = $('shows-grid');
    if (filtered.length === 0) {
      grid.innerHTML = `<div class="empty-hint">No shows match your filter. Try switching categories or city.</div>`;
      return;
    }

    grid.innerHTML = filtered.map((ev) => `
      <article class="show-card" data-event-id="${ev.id}">
        <div class="show-poster">
          <img src="${escapeHtml(ev.posterUrl)}" alt="${escapeHtml(ev.name)}" loading="lazy" />
          <div class="poster-badges">
            <span class="badge badge-cat">${escapeHtml(ev.category)}</span>
            ${ev.queueEnabled ? '<span class="badge badge-queue">QUEUE</span>' : ev.badge ? `<span class="badge badge-hot">${escapeHtml(ev.badge)}</span>` : ''}
          </div>
        </div>
        <div class="show-body">
          <div class="show-date">${escapeHtml(formatDate(ev.startsAt))}</div>
          <h3>${escapeHtml(ev.name)}</h3>
          <div class="show-venue">${escapeHtml(ev.venue)} · ${escapeHtml(ev.city)}</div>
          <div class="show-footer">
            <div>
              <div class="price-tag">${formatINR(ev.minPriceCents)}</div>
              <span class="availability-pill">${ev.availableSeats}/${ev.totalSeats} open</span>
            </div>
            <button type="button" class="btn btn-primary btn-sm" data-open-event="${ev.id}">Select Seats</button>
          </div>
        </div>
      </article>
    `).join('');

    grid.querySelectorAll('[data-open-event]').forEach((btn) => {
      btn.addEventListener('click', () => openBookingStudio(Number(btn.dataset.openEvent)));
    });
  }

  /* ========================================================================
     Booking Studio Modal & Virtual Queue
     ======================================================================== */
  async function openBookingStudio(eventId, skipQueue = false) {
    const ev = state.events.find((e) => e.id === eventId) || state.events[0];
    if (!ev) return;

    state.currentEvent = ev;
    state.selectedSeatIds.clear();
    clearFeedback();
    $('modal-event-meta').textContent = `${ev.category} · ${ev.venue} · ${ev.city}`;
    $('modal-event-title').textContent = ev.name;
    $('booking-modal').classList.remove('hidden');

    resetPanelsToSelection();
    await loadSeatMap(ev.id);
    populateChaosSeats();
    connectSse(ev.id);
    loadAuditEvents(ev.id);

    if (ev.queueEnabled && !skipQueue) {
      startWaitingRoom(ev.id);
    } else {
      $('queue-gate').classList.add('hidden');
      $('studio-grid').classList.remove('hidden');
    }
  }

  function closeBookingStudio() {
    $('booking-modal').classList.add('hidden');
    disconnectSse();
    stopQueuePolling();
  }

  async function startWaitingRoom(eventId) {
    $('queue-gate').classList.remove('hidden');
    $('studio-grid').classList.add('hidden');
    const { ok, data } = await apiFetch(`/api/events/${eventId}/queue/join`, { method: 'POST' });
    if (!ok || !data) {
      $('queue-gate').classList.add('hidden');
      $('studio-grid').classList.remove('hidden');
      return;
    }
    updateQueueUi(data);
    stopQueuePolling();
    state.queueTimer = setInterval(async () => {
      const poll = await apiFetch(`/api/events/${eventId}/queue/status?token=${encodeURIComponent(data.token)}`);
      if (!poll.ok || !poll.data) return;
      updateQueueUi(poll.data);
      if (poll.data.status === 'ADMITTED') {
        stopQueuePolling();
        setTimeout(() => {
          $('queue-gate').classList.add('hidden');
          $('studio-grid').classList.remove('hidden');
          showToast('Admitted from waiting room! Select your seats.', 'info');
        }, 400);
      }
    }, 1000);
  }

  function updateQueueUi(q) {
    $('queue-pos').textContent = q.position === 0 ? 'ADMITTED' : `#${q.position}`;
    $('queue-wait').textContent = `${q.estimatedWaitSeconds}s`;
    $('queue-token-display').textContent = q.token;
    const pct = q.position === 0 ? 100 : Math.max(20, Math.min(95, (1 - q.position / 4) * 100));
    $('queue-progress-fill').style.width = `${pct}%`;
  }

  function stopQueuePolling() {
    if (state.queueTimer) {
      clearInterval(state.queueTimer);
      state.queueTimer = null;
    }
  }

  /* ========================================================================
     Live Seat Map + SSE + Gap Guard
     ======================================================================== */
  async function loadSeatMap(eventId) {
    const { ok, data } = await apiFetch(`/api/events/${eventId}/seats`);
    if (!ok || !Array.isArray(data)) return;
    state.seats = data;
    renderSeatMap();
    populateChaosSeats();
  }

  function connectSse(eventId) {
    disconnectSse();
    const pill = $('modal-sse-status');
    pill.innerHTML = '<span class="live-dot"></span> SSE Connecting';

    const es = new EventSource(`/api/events/${eventId}/seats/stream`);
    state.eventSource = es;

    const setSseLive = () => {
      pill.innerHTML = '<span class="live-dot"></span> SSE Live';
    };

    es.onopen = setSseLive;
    es.addEventListener('connected', setSseLive);

    es.addEventListener('seat-update', (ev) => {
      setSseLive();
      try {
        const diff = JSON.parse(ev.data);
        const seat = state.seats.find((s) => s.id === diff.seatId);
        if (seat) {
          seat.state = diff.toState;
          if (diff.toState !== 'AVAILABLE') {
            state.selectedSeatIds.delete(seat.id);
          }
          renderSeatMap(seat.id);
          updateSelectionSummary();
        }
        loadAuditEvents(eventId);
        refreshTelemetryStatus();
      } catch {
        /* ignore malformed event */
      }
    });

    es.onerror = () => {
      pill.innerHTML = '<span class="live-dot" style="background:#E08A00"></span> Reconnecting';
    };
  }

  function disconnectSse() {
    if (state.eventSource) {
      state.eventSource.close();
      state.eventSource = null;
    }
  }

  function parseRow(seatCode) {
    const m = /^([A-Za-z-]+)(\d+)$/.exec(seatCode);
    return m ? { row: m[1], num: Number(m[2]) } : { row: 'OTHER', num: 0 };
  }

  function detectGapSeatIds() {
    if (!$('toggle-gap-guard').checked || state.selectedSeatIds.size === 0) return new Set();
    const rows = {};
    for (const s of state.seats) {
      const { row } = parseRow(s.seatCode);
      (rows[row] ||= []).push(s);
    }
    const stranded = new Set();
    for (const rowSeats of Object.values(rows)) {
      rowSeats.sort((a, b) => parseRow(a.seatCode).num - parseRow(b.seatCode).num);
      const touched = rowSeats.some((s) => state.selectedSeatIds.has(s.id));
      if (!touched) continue;
      for (let i = 0; i < rowSeats.length; i++) {
        const cur = rowSeats[i];
        const availAfter = cur.state === 'AVAILABLE' && !state.selectedSeatIds.has(cur.id);
        if (!availAfter) continue;
        const leftOcc = i === 0 || rowSeats[i - 1].state !== 'AVAILABLE' || state.selectedSeatIds.has(rowSeats[i - 1].id);
        const rightOcc = i === rowSeats.length - 1 || rowSeats[i + 1].state !== 'AVAILABLE' || state.selectedSeatIds.has(rowSeats[i + 1].id);
        if (leftOcc && rightOcc) {
          stranded.add(cur.id);
        }
      }
    }
    return stranded;
  }

  function renderSeatMap(pulseSeatId = null) {
    const container = $('seat-rows');
    const rowMap = new Map();
    const rowOrder = ['VIP-', 'B', 'A', 'C'];

    for (const s of state.seats) {
      const { row } = parseRow(s.seatCode);
      if (!rowMap.has(row)) rowMap.set(row, []);
      rowMap.get(row).push(s);
    }

    const sortedRows = [...rowMap.keys()].sort((a, b) => {
      const ia = rowOrder.indexOf(a);
      const ib = rowOrder.indexOf(b);
      if (ia !== -1 && ib !== -1) return ia - ib;
      if (ia !== -1) return -1;
      if (ib !== -1) return 1;
      return a.localeCompare(b);
    });

    const strandedIds = detectGapSeatIds();
    const alertBox = $('seatmap-alert');
    if (strandedIds.size > 0) {
      const codes = state.seats.filter((s) => strandedIds.has(s.id)).map((s) => s.seatCode).join(', ');
      alertBox.textContent = `Smart Gap Guard: This leaves seat ${codes} stranded alone. Pick an adjacent seat or toggle Gap Guard off.`;
      alertBox.classList.remove('hidden');
    } else {
      alertBox.classList.add('hidden');
    }

    container.innerHTML = sortedRows.map((row) => {
      const list = rowMap.get(row).sort((a, b) => parseRow(a.seatCode).num - parseRow(b.seatCode).num);
      const label = row.replace('-', '');
      const buttons = list.map((s) => {
        const isSelected = state.selectedSeatIds.has(s.id);
        const visualClass = isSelected ? 'seat-SELECTED' : `seat-${s.state}`;
        const gapClass = strandedIds.has(s.id) ? 'seat-gap-warning' : '';
        const pulseClass = s.id === pulseSeatId ? 'seat-pulse' : '';
        const disabled = s.state !== 'AVAILABLE' && !isSelected;
        return `
          <button
            type="button"
            class="seat-btn ${visualClass} ${gapClass} ${pulseClass}"
            data-seat-id="${s.id}"
            title="${escapeHtml(s.seatCode)} · ${formatINR(s.priceCents)} · ${s.state} (v${s.version})"
            ${disabled ? 'disabled' : ''}
          >
            <span>${escapeHtml(s.seatCode)}</span>
            <small>${formatINR(s.priceCents)}</small>
          </button>
        `;
      }).join('');
      return `
        <div class="seat-row">
          <span class="row-label">${escapeHtml(label)}</span>
          <div class="row-seats">${buttons}</div>
        </div>
      `;
    }).join('');

    container.querySelectorAll('.seat-btn').forEach((btn) => {
      btn.addEventListener('click', () => toggleSeatSelection(Number(btn.dataset.seatId)));
    });
  }

  function toggleSeatSelection(seatId) {
    if (state.selectedSeatIds.has(seatId)) {
      state.selectedSeatIds.delete(seatId);
    } else {
      state.selectedSeatIds.add(seatId);
    }
    renderSeatMap();
    updateSelectionSummary();
  }

  function updateSelectionSummary() {
    const selected = state.seats.filter((s) => state.selectedSeatIds.has(s.id));
    const chips = $('selected-chips');
    if (selected.length === 0) {
      chips.innerHTML = '<span class="empty-hint">Click available seats or use Group Hold.</span>';
      $('selection-total').textContent = '₹0';
      $('btn-hold-seats').disabled = true;
      return;
    }
    chips.innerHTML = selected.map((s) => `<span class="seat-chip">${escapeHtml(s.seatCode)}</span>`).join('');
    const total = selected.reduce((acc, s) => acc + s.priceCents, 0);
    $('selection-total').textContent = formatINR(total);
    $('btn-hold-seats').disabled = false;
  }

  /* ========================================================================
     Hold, Adjacent Group Hold, Checkout & Idempotency
     ======================================================================== */
  async function holdSelectedSeats() {
    if (!state.currentEvent || state.selectedSeatIds.size === 0) return;
    const allowSingleGap = !$('toggle-gap-guard').checked;
    const lockMode = $('lock-mode-select').value;
    state.lockMode = lockMode;
    updateTelemetryLockLabel();

    const { ok, data } = await apiFetch(`/api/events/${state.currentEvent.id}/holds`, {
      method: 'POST',
      body: JSON.stringify({
        userId: USER_ID,
        seatIds: [...state.selectedSeatIds],
        allowSingleGap,
        lockMode,
      }),
    });

    if (!ok) {
      setFeedback(data?.detail || data?.title || 'Could not hold seats.', true);
      showToast(data?.detail || 'Seat hold conflict!', 'error');
      await loadSeatMap(state.currentEvent.id);
      return;
    }

    onHoldCreated(data);
  }

  async function holdAdjacentGroup(count) {
    if (!state.currentEvent) return;
    const lockMode = $('lock-mode-select').value;
    state.lockMode = lockMode;
    updateTelemetryLockLabel();

    const { ok, data } = await apiFetch(`/api/events/${state.currentEvent.id}/holds/adjacent`, {
      method: 'POST',
      body: JSON.stringify({ userId: USER_ID, count, lockMode }),
    });

    if (!ok) {
      showToast(data?.detail || `No ${count} adjacent seats left.`, 'error');
      setFeedback(data?.detail || 'Group hold failed.', true);
      return;
    }

    showToast(`Atomically locked ${count} adjacent seats: ${data.seatCodes.join(', ')}`);
    onHoldCreated(data);
  }

  function onHoldCreated(hold) {
    state.activeBooking = hold;
    state.activeIdemKey = null;
    state.replayCount = 0;
    state.lastHeldSeatIds = hold.seatIds || [];
    state.lastHeldSeatCodes = hold.seatCodes || [];
    state.selectedSeatIds.clear();

    $('panel-selection').classList.add('hidden');
    $('panel-rescue').classList.add('hidden');
    $('panel-confirmed').classList.add('hidden');
    $('panel-active-hold').classList.remove('hidden');
    $('btn-replay-checkout').classList.add('hidden');
    $('webhook-sim-box').classList.add('hidden');
    $('btn-checkout').disabled = false;

    $('active-booking-id').textContent = `#${hold.bookingId}`;
    $('active-seat-codes').textContent = (hold.seatCodes || []).join(', ');
    $('active-booking-status').textContent = hold.status;
    $('active-idem-key').textContent = 'Not generated yet';
    $('hold-storage-pill').textContent = hold.storageBackend === 'REDIS+POSTGRES' ? 'PG+REDIS' : 'PG LOCK';
    $('tele-idem-status').textContent = 'READY';

    startTtlTimer(hold.bookingId, hold.redisTtlSeconds || 600);
    setFeedback(`Locked ${(hold.seatCodes || []).join(', ')} using ${hold.lockModeUsed} lock.`);
    loadSeatMap(hold.eventId);
    loadEvents();
    refreshTelemetryStatus();
  }

  function startTtlTimer(bookingId, initialSeconds) {
    stopTtlTimer();
    state.ttlSecondsLeft = Math.max(0, Math.floor(initialSeconds));
    renderTtlClock();

    state.ttlTimer = setInterval(async () => {
      state.ttlSecondsLeft = Math.max(0, state.ttlSecondsLeft - 1);
      renderTtlClock();
      if (state.ttlSecondsLeft % 10 === 0) {
        const res = await apiFetch(`/api/bookings/${bookingId}/ttl`);
        if (res.ok && res.data) {
          state.ttlSecondsLeft = res.data.secondsRemaining;
          if (res.data.status !== 'PENDING_PAYMENT') {
            stopTtlTimer();
          }
        }
      }
    }, 1000);
  }

  function renderTtlClock() {
    const formatted = formatClock(state.ttlSecondsLeft);
    $('hold-timer-clock').textContent = formatted;
    $('tele-ttl-clock').textContent = state.activeBooking ? formatted : '—';
    $('hold-timer-card').classList.toggle('urgent', state.ttlSecondsLeft > 0 && state.ttlSecondsLeft <= 60);
  }

  function stopTtlTimer() {
    if (state.ttlTimer) {
      clearInterval(state.ttlTimer);
      state.ttlTimer = null;
    }
  }

  async function initiateCheckout(isReplay = false) {
    if (!state.activeBooking) return;
    if (!isReplay || !state.activeIdemKey) {
      state.activeIdemKey = `sl_${crypto.randomUUID().replace(/-/g, '').slice(0, 14)}`;
    }

    const { ok, data } = await apiFetch(`/api/bookings/${state.activeBooking.bookingId}/checkout`, {
      method: 'POST',
      headers: { 'Idempotency-Key': state.activeIdemKey },
      body: JSON.stringify({
        userId: USER_ID,
        holdToken: state.activeBooking.holdToken,
      }),
    });

    if (!ok) {
      setFeedback(data?.detail || 'Checkout failed.', true);
      showToast(data?.detail || 'Checkout error', 'error');
      return;
    }

    $('active-idem-key').textContent = state.activeIdemKey;
    $('btn-replay-checkout').classList.remove('hidden');
    $('webhook-sim-box').classList.remove('hidden');

    if (data.idempotentReplay) {
      state.replayCount += 1;
      $('tele-idem-status').textContent = `REPLAYED x${state.replayCount}`;
      setFeedback(`Idempotent Replay! Returned cached attempt #${data.paymentAttemptId} (${data.providerIntentId}) — no duplicate charge.`);
      showToast('Idempotent replay caught — zero duplicate charge!', 'info');
    } else {
      $('tele-idem-status').textContent = `PROTECTED (${state.activeIdemKey.slice(0, 9)}…)`;
      setFeedback(`Payment intent ${data.providerIntentId} created. Trigger a webhook below to finalize.`);
      showToast('Checkout initiated with Idempotency-Key.');
    }
  }

  async function sendWebhook(eventType, bookingId = null) {
    const targetId = bookingId ?? state.activeBooking?.bookingId;
    if (!targetId) {
      showToast('No active booking to send webhook for.', 'error');
      return null;
    }
    const providerEventId = `evt_${crypto.randomUUID().replace(/-/g, '').slice(0, 14)}`;
    const res = await apiFetch('/api/webhooks/payments', {
      method: 'POST',
      body: JSON.stringify({
        providerEventId,
        eventType,
        bookingId: targetId,
        providerIntentId: 'pi_demo_gateway',
      }),
    });

    if (!res.ok) {
      showToast(res.data?.detail || 'Webhook failed.', 'error');
      return res;
    }

    const wh = res.data;
    if (wh.bookingStatus === 'CONFIRMED') {
      showConfirmed(targetId);
    } else if (wh.bookingStatus === 'NEEDS_RECONCILIATION') {
      await showRescuePanel(targetId);
    } else if (wh.bookingStatus === 'EXPIRED') {
      setFeedback('Payment failed — hold released cleanly back to AVAILABLE.');
      resetPanelsToSelection();
    }

    if (state.currentEvent) {
      loadSeatMap(state.currentEvent.id);
      loadAuditEvents(state.currentEvent.id);
    }
    loadEvents();
    refreshTelemetryStatus();
    return res;
  }

  async function showConfirmed(bookingId) {
    stopTtlTimer();
    const { ok, data } = await apiFetch(`/api/bookings/${bookingId}`);
    $('panel-active-hold').classList.add('hidden');
    $('panel-rescue').classList.add('hidden');
    $('panel-selection').classList.add('hidden');
    $('panel-confirmed').classList.remove('hidden');
    $('ticket-event-name').textContent = data?.eventName || state.currentEvent?.name || 'SeatLock Show';
    $('ticket-seats').textContent = (data?.seatCodes || state.lastHeldSeatCodes).join(', ');
    $('ticket-booking-ref').textContent = `Booking #${bookingId} · CONFIRMED`;
    setFeedback('Booking confirmed and persisted to PostgreSQL.');
    showToast('Seats confirmed!');
  }

  async function showRescuePanel(bookingId) {
    stopTtlTimer();
    const { ok, data } = await apiFetch(`/api/bookings/${bookingId}`);
    if (data && !state.activeBooking) {
      state.activeBooking = { bookingId: data.bookingId, eventId: data.eventId, holdToken: data.holdToken };
    }
    // Always surface the Booking Studio modal so the Rescue card is immediately visible
    $('chaos-drawer').classList.add('hidden');
    $('booking-modal').classList.remove('hidden');
    $('queue-gate').classList.add('hidden');
    $('studio-grid').classList.remove('hidden');
    $('panel-active-hold').classList.add('hidden');
    $('panel-selection').classList.add('hidden');
    $('panel-confirmed').classList.add('hidden');
    $('panel-rescue').classList.remove('hidden');

    const oldSeats = (data?.seatCodes || state.lastHeldSeatCodes).join(', ');
    const suggested = data?.suggestedSeatCode;
    $('rescue-message').textContent = suggested
      ? `Payment received late — Seat ${oldSeats} was reassigned. Switch automatically to ${suggested} or take an instant refund.`
      : `Payment received late — Seat ${oldSeats} was reassigned. No alternatives remain; click for an instant refund.`;
    $('btn-rescue-switch').textContent = suggested ? `Auto-Switch to Seat ${suggested}` : 'No Alternative Available';
    $('btn-rescue-switch').disabled = !suggested;
    showToast('Late webhook caught! Rescue panel activated.', 'info');
  }

  async function rescueAutoSwitch() {
    if (!state.activeBooking) return;
    const { ok, data } = await apiFetch(`/api/bookings/${state.activeBooking.bookingId}/reconcile/switch`, { method: 'POST' });
    if (!ok) {
      showToast(data?.detail || 'Auto-switch failed.', 'error');
      return;
    }
    showToast(data.message);
    await showConfirmed(state.activeBooking.bookingId);
    if (state.currentEvent) loadSeatMap(state.currentEvent.id);
    loadEvents();
    refreshTelemetryStatus();
  }

  async function rescueRefund() {
    if (!state.activeBooking) return;
    const { ok, data } = await apiFetch(`/api/bookings/${state.activeBooking.bookingId}/reconcile/refund`, { method: 'POST' });
    if (!ok) {
      showToast(data?.detail || 'Refund failed.', 'error');
      return;
    }
    showToast(data.message, 'info');
    setFeedback(data.message);
    resetPanelsToSelection();
    refreshTelemetryStatus();
  }

  async function cancelActiveBooking() {
    if (!state.activeBooking) return;
    await apiFetch(`/api/bookings/${state.activeBooking.bookingId}/cancel?userId=${USER_ID}`, { method: 'POST' });
    stopTtlTimer();
    showToast('Hold released cleanly.', 'info');
    resetPanelsToSelection();
    if (state.currentEvent) loadSeatMap(state.currentEvent.id);
    loadEvents();
  }

  function resetPanelsToSelection() {
    state.activeBooking = null;
    state.activeIdemKey = null;
    stopTtlTimer();
    $('panel-selection').classList.remove('hidden');
    $('panel-active-hold').classList.add('hidden');
    $('panel-rescue').classList.add('hidden');
    $('panel-confirmed').classList.add('hidden');
    $('tele-ttl-clock').textContent = '—';
    updateSelectionSummary();
  }

  function setFeedback(msg, isError = false) {
    const el = $('checkout-feedback');
    el.textContent = msg;
    el.style.borderColor = isError ? '#F2A8B5' : '';
    el.style.background = isError ? '#FFF0F3' : '';
    el.classList.remove('hidden');
  }

  function clearFeedback() {
    $('checkout-feedback').classList.add('hidden');
  }

  /* ========================================================================
     Chaos / Debug Lab
     ======================================================================== */
  function populateChaosSeats() {
    const sel = $('chaos-seat-select');
    const source = state.seats.length > 0 ? state.seats : [];
    if (source.length === 0) {
      sel.innerHTML = '<option value="">Open a show first</option>';
      return;
    }
    sel.innerHTML = source
      .map((s) => `<option value="${s.id}">${escapeHtml(s.seatCode)} (${s.state})</option>`)
      .join('');
  }

  async function fireConcurrentRace() {
    if (!state.currentEvent) {
      await openBookingStudio(state.events[0]?.id || 1, true);
    }
    const seatId = Number($('chaos-seat-select').value);
    if (!seatId) {
      showToast('Pick a target seat first.', 'error');
      return;
    }
    const count = Number($('chaos-concurrency').value) || 2;
    const lockMode = $('lock-mode-select').value;
    const resultsBox = $('chaos-race-results');
    resultsBox.innerHTML = `<span class="empty-hint">Firing ${count} simultaneous HTTP requests…</span>`;

    const t0 = performance.now();
    const promises = Array.from({ length: count }, (_, idx) =>
      apiFetch(`/api/events/${state.currentEvent.id}/holds`, {
        method: 'POST',
        body: JSON.stringify({
          userId: 500 + idx,
          seatIds: [seatId],
          allowSingleGap: true,
          lockMode,
        }),
      }).then((r) => ({ ...r, reqNum: idx + 1, ms: Math.round(performance.now() - t0) }))
    );

    const results = await Promise.all(promises);
    resultsBox.innerHTML = results.map((r) => {
      const won = r.status === 201;
      return `
        <div class="race-row ${won ? 'race-win' : 'race-conflict'}">
          <span>Req #${r.reqNum} · User ${500 + r.reqNum - 1}</span>
          <span>${r.status} ${won ? 'WON' : 'CONFLICT'} (${r.ms}ms)</span>
        </div>
      `;
    }).join('');

    await loadSeatMap(state.currentEvent.id);
    await loadAuditEvents(state.currentEvent.id);
    loadEvents();
    showToast(`Race finished: ${results.filter((r) => r.status === 201).length} winner, ${results.filter((r) => r.status !== 201).length} blocked!`);
  }

  function appendChaosLog(text, isWin = true) {
    const log = $('chaos-webhook-log');
    if (log.querySelector('.empty-hint')) log.innerHTML = '';
    const row = document.createElement('div');
    row.className = `race-row ${isWin ? 'race-win' : 'race-conflict'}`;
    row.textContent = text;
    log.prepend(row);
  }

  async function chaosForceExpire() {
    if (!state.activeBooking) {
      showToast('Hold a seat first inside any show.', 'error');
      return;
    }
    const { ok, data } = await apiFetch(`/api/chaos/bookings/${state.activeBooking.bookingId}/expire`, { method: 'POST' });
    if (!ok) {
      appendChaosLog(`Expire failed: ${data?.detail || 'error'}`, false);
      return;
    }
    stopTtlTimer();
    $('active-booking-status').textContent = 'EXPIRED';
    appendChaosLog(`Step A: Booking #${data.bookingId} force-expired. Seats released!`, true);
    if (state.currentEvent) loadSeatMap(state.currentEvent.id);
    loadEvents();
  }

  async function chaosStealSeat() {
    if (!state.currentEvent || state.lastHeldSeatIds.length === 0) {
      showToast('Run Step A after holding a seat first.', 'error');
      return;
    }
    const holdRes = await apiFetch(`/api/events/${state.currentEvent.id}/holds`, {
      method: 'POST',
      body: JSON.stringify({
        userId: CHAOS_RIVAL_USER_ID,
        seatIds: state.lastHeldSeatIds,
        allowSingleGap: true,
        lockMode: 'PESSIMISTIC',
      }),
    });
    if (!holdRes.ok) {
      appendChaosLog(`Step B failed: ${holdRes.data?.detail || 'seat unavailable'}`, false);
      return;
    }
    const rivalWh = await apiFetch('/api/webhooks/payments', {
      method: 'POST',
      body: JSON.stringify({
        providerEventId: `evt_rival_${crypto.randomUUID().replace(/-/g, '').slice(0, 10)}`,
        eventType: 'payment.succeeded',
        bookingId: holdRes.data.bookingId,
        providerIntentId: 'pi_rival_demo',
      }),
    });
    if (!rivalWh.ok) {
      appendChaosLog(`Step B webhook failed: ${rivalWh.data?.detail || 'error'}`, false);
      return;
    }
    appendChaosLog(`Step B: Rival User #999 booked ${state.lastHeldSeatCodes.join(', ')} (Booking #${holdRes.data.bookingId})!`, true);
    if (state.currentEvent) {
      await loadSeatMap(state.currentEvent.id);
      await loadAuditEvents(state.currentEvent.id);
    }
    loadEvents();
  }

  async function chaosSendLateWebhook() {
    if (!state.activeBooking) {
      showToast('No expired booking found. Hold a seat and run Step A first.', 'error');
      return;
    }
    const res = await sendWebhook('payment.succeeded', state.activeBooking.bookingId);
    if (res?.ok) {
      appendChaosLog(`Step C: Late webhook → ${res.data.bookingStatus} (${res.data.outcome})`, true);
    }
  }

  /* ========================================================================
     Live Architecture Telemetry
     ======================================================================== */
  function updateTelemetryLockLabel() {
    $('tele-lock-mode').textContent = state.lockMode === 'OPTIMISTIC'
      ? 'OPTIMISTIC (@Version)'
      : 'PESSIMISTIC (FOR UPDATE)';
  }

  async function refreshTelemetryStatus() {
    const { ok, data } = await apiFetch('/api/telemetry/status');
    if (!ok || !data) return;
    $('tele-redis-status').textContent = data.redisStatus === 'UP' ? 'REDIS UP' : 'PG FALLBACK';
    $('tele-recon-count').textContent = data.reconciliationQueueCount;
    $('system-live-label').textContent = data.redisStatus === 'UP' ? 'LIVE · REDIS' : 'LIVE · PG';
  }

  async function loadAuditEvents(eventId = null) {
    const q = eventId ? `?eventId=${eventId}` : '';
    const { ok, data } = await apiFetch(`/api/telemetry/audit-events${q}`);
    if (!ok || !Array.isArray(data)) return;
    const body = $('audit-rows-body');
    body.innerHTML = data.slice(0, 18).map((ev) => `
      <div class="audit-row">
        <span>#${ev.id}</span>
        <span>${escapeHtml(ev.seatCode)}</span>
        <span>${escapeHtml(ev.fromState || '—')} → ${escapeHtml(ev.toState)}</span>
        <span>${escapeHtml(ev.reason)}</span>
        <span>${new Date(ev.occurredAt).toLocaleTimeString('en-IN')}</span>
      </div>
    `).join('');
  }

  /* ========================================================================
     Event Listeners
     ======================================================================== */
  function bindEvents() {
    $('category-bar').addEventListener('click', (e) => {
      const btn = e.target.closest('.cat-pill');
      if (!btn) return;
      document.querySelectorAll('.cat-pill').forEach((p) => {
        p.classList.remove('active');
        p.setAttribute('aria-selected', 'false');
      });
      btn.classList.add('active');
      btn.setAttribute('aria-selected', 'true');
      state.activeCategory = btn.dataset.category;
      renderShowsGrid();
    });

    $('search-input').addEventListener('input', (e) => {
      state.searchQuery = e.target.value;
      renderShowsGrid();
    });

    $('city-filter').addEventListener('change', (e) => {
      state.activeCity = e.target.value;
      renderShowsGrid();
    });

    $('hero-browse-btn').addEventListener('click', () => {
      $('catalog-section').scrollIntoView({ behavior: 'smooth' });
    });

    $('hero-demo-race-btn').addEventListener('click', async () => {
      $('chaos-drawer').classList.remove('hidden');
      $('telemetry-dock').classList.remove('hidden');
      if (!state.currentEvent && state.events.length > 0) {
        await openBookingStudio(state.events[0].id, true);
      }
    });

    $('btn-close-modal').addEventListener('click', closeBookingStudio);
    $('btn-skip-queue').addEventListener('click', () => {
      stopQueuePolling();
      $('queue-gate').classList.add('hidden');
      $('studio-grid').classList.remove('hidden');
    });

    $('toggle-gap-guard').addEventListener('change', renderSeatMap);
    $('lock-mode-select').addEventListener('change', (e) => {
      state.lockMode = e.target.value;
      updateTelemetryLockLabel();
    });

    document.querySelectorAll('[data-group-count]').forEach((btn) => {
      btn.addEventListener('click', () => holdAdjacentGroup(Number(btn.dataset.groupCount)));
    });

    $('btn-hold-seats').addEventListener('click', holdSelectedSeats);
    $('btn-checkout').addEventListener('click', () => initiateCheckout(false));
    $('btn-replay-checkout').addEventListener('click', () => initiateCheckout(true));
    $('btn-sim-pay-ok').addEventListener('click', () => sendWebhook('payment.succeeded'));
    $('btn-sim-pay-fail').addEventListener('click', () => sendWebhook('payment.failed'));
    $('btn-cancel-booking').addEventListener('click', cancelActiveBooking);
    $('btn-rescue-switch').addEventListener('click', rescueAutoSwitch);
    $('btn-rescue-refund').addEventListener('click', rescueRefund);
    $('btn-book-more').addEventListener('click', () => {
      resetPanelsToSelection();
      if (state.currentEvent) loadSeatMap(state.currentEvent.id);
    });

    $('btn-toggle-chaos').addEventListener('click', () => {
      $('chaos-drawer').classList.toggle('hidden');
      populateChaosSeats();
    });
    $('btn-close-chaos').addEventListener('click', () => $('chaos-drawer').classList.add('hidden'));
    $('btn-fire-race').addEventListener('click', fireConcurrentRace);
    $('btn-chaos-expire').addEventListener('click', chaosForceExpire);
    $('btn-chaos-steal').addEventListener('click', chaosStealSeat);
    $('btn-chaos-late-webhook').addEventListener('click', chaosSendLateWebhook);

    $('btn-toggle-telemetry').addEventListener('click', () => {
      $('telemetry-dock').classList.toggle('hidden');
      refreshTelemetryStatus();
      loadAuditEvents(state.currentEvent?.id || null);
    });
    $('btn-close-telemetry').addEventListener('click', () => $('telemetry-dock').classList.add('hidden'));
  }

  async function init() {
    bindEvents();
    await loadEvents();
    await refreshTelemetryStatus();
    await loadAuditEvents();
    state.telemetryTimer = setInterval(refreshTelemetryStatus, 10000);
  }

  init();
})();
