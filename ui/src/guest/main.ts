import { newIdentity } from './identity';
import { parseRoomLink, type RoomLink } from './link';
import { GuestRoom, type Member } from './room';
import { mountStyles } from './style';
import { el, clear } from './dom';

const root = document.getElementById('guest')!;
mountStyles();

const EMOJI = ['👍', '😂', '😮', '❤️', '👏', '🔥'];

function show(message: string, kind: 'error' | 'info' = 'info') {
  clear(root);
  root.append(el('main', { class: 'card' }, el('h1', {}, 'PeerNexus'), el('p', { class: kind, 'data-testid': 'guest-message' }, message)));
}

let link: RoomLink;
try { link = parseRoomLink(location.href); } catch (e) { show((e as Error).message, 'error'); throw e; }

join();

function join() {
  clear(root);
  const name = el('input', { type: 'text', maxlength: '40', placeholder: 'Your name', 'data-testid': 'guest-name', autocomplete: 'nickname' }) as HTMLInputElement;
  const button = el('button', { type: 'submit', class: 'primary', 'data-testid': 'guest-join' }, 'Join the room');
  const status = el('p', { class: 'info', 'aria-live': 'polite', 'data-testid': 'guest-status' }, '');
  const form = el('form', { class: 'card' },
    el('h1', {}, 'PeerNexus'),
    el('p', {}, link.name ? `You are invited to “${link.name}”.` : 'You are invited to a room.'),
    el('p', { class: 'small' }, 'You join as a guest in your browser: chat, reactions, the call and what the host shares. Nothing is downloaded to your computer.'),
    el('label', {}, 'Your name', name), button, status);
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const chosen = name.value.trim() || 'Guest';
    button.setAttribute('disabled', '');
    status.textContent = 'Connecting…';
    void enter(chosen).catch((e: Error) => { status.textContent = e.message; status.className = 'error'; button.removeAttribute('disabled'); });
  });
  root.append(form);
  name.focus();
}

async function enter(name: string) {
  const me = newIdentity();
  const view = buildRoom(name);
  const room = new GuestRoom(link, me, view.events);
  view.attach(room);
  await room.join(name);
  view.start();
}

function buildRoom(myName: string) {
  const members = el('ul', { class: 'members', 'data-testid': 'members' });
  const log = el('ol', { class: 'log', 'data-testid': 'chat-log', 'aria-live': 'polite' });
  const input = el('input', { type: 'text', maxlength: '500', placeholder: 'Say something', 'data-testid': 'chat-input' }) as HTMLInputElement;
  const send = el('button', { type: 'submit', 'data-testid': 'chat-send' }, 'Send');
  const title = el('h1', { 'data-testid': 'room-title' }, 'Room');
  const notice = el('p', { class: 'notice', role: 'status', 'data-testid': 'notice' }, '');
  const reactions = el('div', { class: 'reactions', 'data-testid': 'reactions' });
  const floating = el('div', { class: 'floating', 'aria-hidden': 'true' });
  const stage = el('section', { class: 'stage', 'data-testid': 'stage', hidden: '' });
  const leave = el('button', { type: 'button', 'data-testid': 'guest-leave' }, 'Leave');
  const form = el('form', { class: 'chat-form' }, input, send);
  let room: GuestRoom | null = null;

  const line = (who: string, text: string, own = false) => {
    const row = el('li', { class: own ? 'own' : '' }, el('b', {}, who + ': '), el('span', {}, text));
    log.append(row);
    log.scrollTop = log.scrollHeight;
  };
  const fly = (emoji: string) => {
    const e = el('span', { class: 'fly' }, emoji);
    e.style.left = `${10 + Math.random() * 80}%`;
    floating.append(e);
    setTimeout(() => e.remove(), 2400);
  };
  const nameOf = (m: Member | null) => (m ? m.name : 'Someone');

  for (const emoji of EMOJI) {
    const b = el('button', { type: 'button', class: 'emoji', 'data-testid': 'react', 'aria-label': `React ${emoji}` }, emoji);
    b.addEventListener('click', () => { room?.sendReaction(emoji); fly(emoji); });
    reactions.append(b);
  }
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const text = input.value.trim();
    if (!text || !room) return;
    room.sendChat(text);
    line(myName, text, true);
    input.value = '';
  });
  leave.addEventListener('click', () => { room?.leave(); });

  const events = {
    members(list: Member[], roomName: string) {
      title.textContent = roomName || 'Room';
      clear(members);
      for (const m of list) {
        members.append(el('li', { class: m.present ? '' : 'away', 'data-testid': 'member' },
          m.name, m.host ? el('span', { class: 'tag' }, 'host') : '', m.id === room?.myId ? el('span', { class: 'tag' }, 'you') : '', m.present ? '' : el('span', { class: 'tag' }, 'away')));
      }
      members.setAttribute('data-count', String(list.filter((m) => m.present).length));
    },
    chat(from: Member | null, text: string) { line(nameOf(from), text); },
    react(from: Member | null, emoji: string) { fly(emoji); notice.textContent = ''; void from; },
    message(_from: Member | null, _type: number, _body: Uint8Array, _direct: boolean) { /* the features below listen here */ },
    notice(text: string) { notice.textContent = text; },
    closed(reason: string) { show(reason === 'left' ? 'You left the room. You can close this page.' : `The room is closed for you: ${reason}`, reason === 'left' ? 'info' : 'error'); }
  };

  return {
    events,
    attach(r: GuestRoom) { room = r; },
    start() {
      clear(root);
      root.append(el('div', { class: 'room' },
        el('header', {}, title, leave),
        notice, stage,
        el('div', { class: 'cols' },
          el('aside', {}, el('h2', {}, 'In the room'), members),
          el('section', { class: 'chat' }, el('h2', {}, 'Chat'), log, form, reactions)),
        floating));
    }
  };
}
