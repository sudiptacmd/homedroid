'use strict';

const shareCopy = {
  en: {
    title: 'Direct Share',
    lead: 'Open this page on both devices, then choose who to send to.',
    devices: 'Available devices', thisDevice: 'This device: {name}',
    looking: 'Looking for devices…', none: 'Open Direct Share on another device on this network.',
    busyPeer: '{name} is busy', choosePeer: 'Connect to {name}', peerLeft: 'That device is busy or has left. Try again.',
    computer: 'Computer {code}', phone: 'Phone {code}', tablet: 'Tablet {code}', browser: 'Browser {code}',
    lanHttp: 'Files are encrypted in transit. On this HTTP page, device identity cannot be verified. Use it on a network you trust.',
    lanOnly: 'Open the same Direct Share address on both devices from the local network.',
    create: 'Create invitation', join: 'Join transfer', disconnect: 'Disconnect', dashboard: 'Open dashboard',
    inviteLabel: 'One-time invitation link', copy: 'Copy link', copied: 'Invitation copied.',
    copyManually: 'Select and copy the invitation link.',
    https: 'Open this page at a trusted HTTPS address. Use your existing HTTPS reverse proxy or enable the dashboard’s private HTTPS address with Tailscale.',
    unsupported: 'This browser does not support direct file transfers. Try a current browser.',
    signIn: 'Sign in to the dashboard at this address, then return to create an invitation.',
    inviteReady: 'Send this link privately to the other device. It expires in five minutes.',
    inviteReceived: 'Join this invitation to connect to the other browser.',
    expired: 'This invitation expired or has already been used. Ask for a new link.',
    busy: 'Too many invitations are open. Wait for an invitation to expire and try again.',
    connecting: 'Looking for a direct path between devices…',
    connected: 'Direct encrypted connection active.', connectedTo: 'Connected to {name}.',
    noPath: 'A direct connection could not be established. Check that both devices are on the same network and can reach each other.',
    closed: 'Connection closed.',
    offline: 'Could not reach Homedroid to finish pairing. Try a new invitation.',
    protocol: 'The transfer was interrupted. Reconnect to try again.',
    sendTitle: 'Send files', receiveTitle: 'Incoming file', choose: 'Choose files', send: 'Send',
    accept: 'Accept', decline: 'Decline', download: 'Download {name}',
    awaiting: 'Waiting for the other device to accept…', finishing: 'Waiting for the other device to finish saving…',
    sent: 'Received by the other device.', declined: 'The other device declined this file.',
    saved: 'File saved.', ready: 'File received and ready to download.', downloadFirst: 'Download the previous file before accepting this one.',
    tooLarge: 'This browser can receive files up to {limit} each. Try a browser that can save directly to disk.',
    saveError: 'Could not open the destination file. Choose another location and try again.',
    progress: '{bytes} of {total} · {rate}/s',
  },
  'pt-BR': {
    title: 'Compartilhamento direto',
    lead: 'Abra esta página nos dois dispositivos e escolha para quem enviar.',
    devices: 'Dispositivos disponíveis', thisDevice: 'Este dispositivo: {name}',
    looking: 'Buscando dispositivos…', none: 'Abra o compartilhamento direto em outro dispositivo nesta rede.',
    busyPeer: '{name} está ocupado', choosePeer: 'Conectar a {name}', peerLeft: 'O dispositivo está ocupado ou saiu. Tente novamente.',
    computer: 'Computador {code}', phone: 'Celular {code}', tablet: 'Tablet {code}', browser: 'Navegador {code}',
    lanHttp: 'Os arquivos são criptografados em trânsito. Nesta página HTTP, não é possível verificar a identidade dos dispositivos. Use uma rede de confiança.',
    lanOnly: 'Abra o mesmo endereço do compartilhamento direto nos dois dispositivos da rede local.',
    create: 'Criar convite', join: 'Aceitar convite', disconnect: 'Desconectar', dashboard: 'Abrir painel',
    inviteLabel: 'Link de convite de uso único', copy: 'Copiar link', copied: 'Convite copiado.',
    copyManually: 'Selecione e copie o link de convite.',
    https: 'Abra esta página em um endereço HTTPS confiável. Use seu proxy reverso HTTPS ou ative o endereço HTTPS privado do painel com o Tailscale.',
    unsupported: 'Este navegador não aceita transferências diretas. Experimente um navegador atualizado.',
    signIn: 'Entre no painel neste endereço e volte para criar um convite.',
    inviteReady: 'Envie este link em particular para o outro dispositivo. O link expira em cinco minutos.',
    inviteReceived: 'Aceite este convite para se conectar ao outro navegador.',
    expired: 'Este convite expirou ou já foi usado. Peça um novo link.',
    busy: 'Há convites abertos demais. Aguarde até que um convite expire e tente novamente.',
    connecting: 'Buscando uma conexão direta entre os dispositivos…',
    connected: 'Conexão direta e criptografada ativa.', connectedTo: 'Conectado a {name}.',
    noPath: 'Não foi possível estabelecer uma conexão direta. Confira se os dispositivos estão na mesma rede e conseguem se comunicar.',
    closed: 'Conexão encerrada.',
    offline: 'Não foi possível acessar o Homedroid para concluir o pareamento. Tente um novo convite.',
    protocol: 'A transferência foi interrompida. Reconecte para tentar novamente.',
    sendTitle: 'Enviar arquivos', receiveTitle: 'Arquivo a receber', choose: 'Escolher arquivos', send: 'Enviar',
    accept: 'Aceitar', decline: 'Recusar', download: 'Baixar {name}',
    awaiting: 'Aguardando a confirmação do outro dispositivo…', finishing: 'Aguardando o outro dispositivo terminar de salvar…',
    sent: 'Recebido pelo outro dispositivo.', declined: 'O outro dispositivo recusou este arquivo.',
    saved: 'Arquivo salvo.', ready: 'Arquivo recebido e pronto para baixar.', downloadFirst: 'Baixe o arquivo anterior antes de aceitar este.',
    tooLarge: 'Este navegador recebe arquivos de até {limit} cada. Experimente um navegador que possa salvar diretamente no disco.',
    saveError: 'Não foi possível abrir o arquivo de destino. Escolha outro local e tente novamente.',
    progress: '{bytes} de {total} · {rate}/s',
  },
  ar: {
    title: 'المشاركة المباشرة',
    lead: 'افتح هذه الصفحة على الجهازين، ثم اختر الجهاز الذي تريد الإرسال إليه.',
    devices: 'الأجهزة المتاحة', thisDevice: 'هذا الجهاز: {name}',
    looking: 'جارٍ البحث عن أجهزة…', none: 'افتح المشاركة المباشرة على جهاز آخر على هذه الشبكة.',
    busyPeer: '{name} مشغول', choosePeer: 'الاتصال بـ {name}', peerLeft: 'ذلك الجهاز مشغول أو غادر. حاول مجددًا.',
    computer: 'حاسوب {code}', phone: 'هاتف {code}', tablet: 'جهاز لوحي {code}', browser: 'متصفح {code}',
    lanHttp: 'الملفات مشفّرة أثناء النقل. على صفحة HTTP هذه لا يمكن التحقق من هوية الأجهزة. استخدمها على شبكة تثق بها.',
    lanOnly: 'افتح عنوان المشاركة المباشرة نفسه على الجهازين من الشبكة المحلية.',
    create: 'إنشاء دعوة', join: 'قبول الدعوة', disconnect: 'قطع الاتصال', dashboard: 'فتح لوحة التحكم',
    inviteLabel: 'رابط دعوة يُستخدم مرة واحدة', copy: 'نسخ الرابط', copied: 'تم نسخ الدعوة.',
    copyManually: 'حدّد رابط الدعوة وانسخه.',
    https: 'افتح هذه الصفحة على عنوان HTTPS موثوق. استخدم وكيل HTTPS العكسي الموجود لديك أو فعّل عنوان HTTPS الخاص بلوحة التحكم عبر Tailscale.',
    unsupported: 'هذا المتصفح لا يدعم نقل الملفات المباشر. جرّب متصفحًا حديثًا.',
    signIn: 'سجّل الدخول إلى لوحة التحكم على هذا العنوان، ثم عُد لإنشاء دعوة.',
    inviteReady: 'أرسل هذا الرابط بشكل خاص إلى الجهاز الآخر. تنتهي صلاحيته بعد خمس دقائق.',
    inviteReceived: 'اقبل هذه الدعوة للاتصال بالمتصفح الآخر.',
    expired: 'انتهت صلاحية هذه الدعوة أو سبق استخدامها. اطلب رابطًا جديدًا.',
    busy: 'هناك دعوات مفتوحة كثيرة. انتظر حتى تنتهي صلاحية إحداها ثم حاول مجددًا.',
    connecting: 'جارٍ البحث عن مسار مباشر بين الجهازين…',
    connected: 'الاتصال المباشر المشفّر يعمل.', connectedTo: 'متصل بـ {name}.',
    noPath: 'تعذّر إنشاء اتصال مباشر. تأكد أن الجهازين على الشبكة نفسها ويستطيع كل منهما الوصول إلى الآخر.',
    closed: 'أُغلق الاتصال.',
    offline: 'تعذّر الوصول إلى Homedroid لإكمال الإقران. جرّب دعوة جديدة.',
    protocol: 'انقطع النقل. أعد الاتصال للمحاولة مجددًا.',
    sendTitle: 'إرسال ملفات', receiveTitle: 'ملف وارد', choose: 'اختيار ملفات', send: 'إرسال',
    accept: 'قبول', decline: 'رفض', download: 'تنزيل {name}',
    awaiting: 'بانتظار قبول الجهاز الآخر…', finishing: 'بانتظار انتهاء الجهاز الآخر من الحفظ…',
    sent: 'استلمه الجهاز الآخر.', declined: 'رفض الجهاز الآخر هذا الملف.',
    saved: 'تم حفظ الملف.', ready: 'تم استلام الملف وهو جاهز للتنزيل.', downloadFirst: 'نزّل الملف السابق قبل قبول هذا الملف.',
    tooLarge: 'هذا المتصفح يستقبل ملفات حتى {limit} لكل ملف. جرّب متصفحًا يستطيع الحفظ مباشرةً على القرص.',
    saveError: 'تعذّر فتح الملف الوجهة. اختر موقعًا آخر وحاول مجددًا.',
    progress: '{bytes} من {total} · {rate}/ث',
  },
};

const channelName = 'homedroid-direct-share-v1';
const chunkBytes = 64 * 1024;
const queueBytes = 2 * 1024 * 1024;
const creditStep = 1024 * 1024;
const creditWindow = 4 * creditStep;
const memoryLimit = 128 * 1024 * 1024;
const invitationPattern = /^#join=([a-f0-9]{32})\.([a-f0-9]{64})$/;

function safeFileName(name) {
  const cleaned = name.replace(/[\x00-\x1f\x7f/\\:*?"<>|\u202a-\u202e\u2066-\u2069]/g, '_').trim().replace(/[. ]+$/, '');
  return cleaned.slice(0, 240) || 'file';
}

function validFileOffer(message) {
  return typeof message.name === 'string' && message.name.length > 0 && message.name.length <= 240 &&
    Number.isSafeInteger(message.size) && message.size >= 0;
}

function memorySink() {
  const parts = [];
  return {
    write: part => parts.push(part),
    finish: () => new Blob(parts, {type: 'application/octet-stream'}),
    abort: () => { parts.length = 0; },
  };
}

// Acknowledgements follow disk writes. This bounds in-flight data even when the network
// can deliver faster than the receiver saves. SCTP handles ordering and retransmissions.
class FilePipe {
  constructor(channel, maxMessageSize, notify) {
    if (channel.label !== channelName || !channel.ordered || channel.maxRetransmits != null || channel.maxPacketLifeTime != null) {
      throw new Error('Invalid file channel');
    }
    this.channel = channel;
    this.chunkSize = Math.min(chunkBytes, maxMessageSize > 0 ? maxMessageSize : chunkBytes);
    this.notify = notify;
    this.nextId = 0;
    this.lastIncomingId = 0;
    this.pending = Promise.resolve();
    this.queuedBytes = 0;
    this.queuedControls = 0;
    this.closed = false;
    channel.binaryType = 'arraybuffer';
    channel.bufferedAmountLowThreshold = queueBytes / 2;
    channel.addEventListener('bufferedamountlow', () => this.wake?.());
    channel.addEventListener('message', e => this.enqueue(e.data));
    channel.addEventListener('error', () => this.close('protocol'));
    channel.addEventListener('close', () => this.close());
  }

  control(type, file, extra = {}) {
    this.channel.send(JSON.stringify({type, id: file.id, ...extra}));
  }

  enqueue(data) {
    if (this.closed) return;
    const bytes = data instanceof ArrayBuffer ? data.byteLength : 0;
    this.queuedBytes += bytes;
    if (!bytes) this.queuedControls++;
    if (this.queuedBytes > creditWindow || this.queuedControls > 64) return this.close('protocol');
    this.pending = this.pending.then(async () => {
      if (!this.closed) await this.receive(data);
    }).catch(() => this.close('protocol')).finally(() => {
      this.queuedBytes -= bytes;
      if (!bytes) this.queuedControls--;
    });
  }

  async receive(data) {
    const incoming = this.incoming;
    if (data instanceof ArrayBuffer) {
      if (!incoming?.sink || !data.byteLength || data.byteLength > chunkBytes || incoming.bytes + data.byteLength > incoming.size ||
          incoming.bytes + data.byteLength > incoming.credit + creditWindow) throw new Error('Invalid file data');
      await incoming.sink.write(data);
      if (this.closed) return;
      incoming.bytes += data.byteLength;
      if (incoming.bytes - incoming.credit >= creditStep) {
        incoming.credit = incoming.bytes;
        this.control('flow', incoming, {bytes: incoming.credit});
      }
      this.notify('progress');
      return;
    }
    if (typeof data !== 'string' || data.length > 2048) throw new Error('Invalid file control');
    const message = JSON.parse(data);
    const outgoing = this.outgoing;
    if (message?.type === 'file' && !incoming && message.id === this.lastIncomingId + 1 && validFileOffer(message)) {
      this.lastIncomingId = message.id;
      this.incoming = {id: message.id, name: safeFileName(message.name), size: message.size, bytes: 0, credit: 0};
      this.notify('offer', this.incoming);
    } else if (message?.type === 'done' && incoming?.sink && message.id === incoming.id && incoming.bytes === incoming.size) {
      const blob = await incoming.sink.finish();
      if (this.closed) return;
      this.control('ack', incoming);
      this.incoming = null;
      this.notify('received', incoming, blob);
    } else if (outgoing && message?.id === outgoing.id) {
      this.receiveReply(message, outgoing);
    } else {
      throw new Error('Unexpected file control');
    }
  }

  receiveReply(message, file) {
    switch (message.type) {
      case 'accept':
        if (file.state !== 'awaiting') break;
        file.state = 'sending';
        file.start = performance.now();
        this.notify('progress');
        this.pump(file).catch(() => this.close('protocol'));
        return;
      case 'flow':
        if (file.state === 'awaiting' || !Number.isSafeInteger(message.bytes) || message.bytes <= file.credit || message.bytes > file.bytes) break;
        file.credit = message.bytes;
        this.wake?.();
        return;
      case 'decline':
        if (file.state !== 'awaiting') break;
        return this.finishOutgoing('declined');
      case 'ack':
        if (file.state !== 'finishing') break;
        return this.finishOutgoing('sent');
    }
    throw new Error('Unexpected file reply');
  }

  send(source) {
    if (this.closed || this.outgoing) return Promise.resolve('protocol');
    const file = this.outgoing = {id: ++this.nextId, source, name: safeFileName(source.name), size: source.size, bytes: 0, credit: 0, state: 'awaiting'};
    const done = new Promise(resolve => { file.resolve = resolve; });
    try {
      this.control('file', file, {name: file.name, size: file.size});
      this.notify('progress');
    } catch (e) {
      this.close('protocol');
    }
    return done;
  }

  async pump(file) {
    while (!this.closed && file.bytes < file.size) {
      const end = Math.min(file.bytes + this.chunkSize, file.size);
      if (this.channel.bufferedAmount > queueBytes || end > file.credit + creditWindow) {
        await new Promise(resolve => { this.wake = resolve; });
        this.wake = null;
        continue;
      }
      const data = await file.source.slice(file.bytes, end).arrayBuffer();
      if (this.closed) return;
      if (data.byteLength !== end - file.bytes) throw new Error('File changed during transfer');
      this.channel.send(data);
      file.bytes = end;
      this.notify('progress');
    }
    if (this.closed) return;
    file.state = 'finishing';
    this.control('done', file);
    this.notify('progress');
  }

  accept(file, sink) {
    if (this.closed || this.incoming !== file || file.sink) return false;
    file.sink = sink;
    file.start = performance.now();
    try { this.control('accept', file); } catch (e) { this.close('protocol'); return false; }
    this.notify('progress');
    return true;
  }

  decline(file) {
    if (this.closed || this.incoming !== file || file.sink) return;
    try { this.control('decline', file); } catch (e) { this.close('protocol'); return; }
    this.incoming = null;
    this.notify('progress');
  }

  finishOutgoing(result) {
    const file = this.outgoing;
    this.outgoing = null;
    file?.resolve(result);
    this.notify('progress');
  }

  close(reason = 'closed') {
    if (this.closed) return;
    this.closed = true;
    this.wake?.();
    const file = this.incoming;
    this.incoming = null;
    if (file?.sink) this.pending.then(() => file.sink.abort()).catch(() => {});
    this.finishOutgoing(reason);
    this.channel.close();
    this.notify('closed', reason);
  }
}

async function gatheredDescription(peer, description) {
  await peer.setLocalDescription(description);
  if (peer.iceGatheringState !== 'complete') await new Promise((resolve, reject) => {
    const timer = setTimeout(() => finish(new Error('noPath')), 12000);
    const onChange = () => {
      if (peer.iceGatheringState === 'complete') finish();
      else if (peer.signalingState === 'closed') finish(new Error('closed'));
    };
    function finish(error) {
      clearTimeout(timer);
      peer.removeEventListener('icegatheringstatechange', onChange);
      peer.removeEventListener('signalingstatechange', onChange);
      if (error) reject(error); else resolve();
    }
    peer.addEventListener('icegatheringstatechange', onChange);
    peer.addEventListener('signalingstatechange', onChange);
    onChange();
  });
  return peer.localDescription.toJSON();
}

async function signalRequest(action, body = {}, {keepalive = false, signal} = {}) {
  let response;
  try {
    response = await fetch('/api/direct-share/' + action, {
      method: 'POST', credentials: action === 'create' ? 'same-origin' : 'omit', cache: 'no-store', keepalive, signal,
      headers: {'Content-Type': 'application/json', 'X-Homedroid-Request': '1'}, body: JSON.stringify(body),
    });
  } catch (e) { throw new Error('offline'); }
  if (!response.ok) throw new Error(({401: 'signIn', 403: 'lanOnly', 404: 'expired', 409: 'expired', 429: 'busy'})[response.status] || 'offline');
  return response.json();
}

function directShare() {
  const locale = /^pt(?:-|$)/i.test(navigator.language) ? 'pt-BR' : /^ar(?:-|$)/i.test(navigator.language) ? 'ar' : 'en';
  const copy = (key, values = {}) => shareCopy[locale][key].replace(/\{(\w+)\}/g, (_, name) => values[name]);
  const number = new Intl.NumberFormat(locale, {maximumFractionDigits: 1, numberingSystem: 'latn'});
  const byId = id => document.getElementById(id);
  const show = (id, visible) => { byId(id).hidden = !visible; };
  const text = (id, value) => { byId(id).textContent = value; };
  const status = (key, error = false) => {
    text('status', key ? copy(key) : '');
    byId('status').classList.toggle('error', error);
  };
  const announce = (key, error = false) => {
    text('note', key ? copy(key) : '');
    byId('note').classList.toggle('sr-only', !error);
    byId('note').classList.toggle('error', error);
  };
  const formatBytes = bytes => {
    let unit = 0;
    while (bytes >= 1024 && unit < 4) { bytes /= 1024; unit++; }
    return `${number.format(bytes)} ${['B', 'KiB', 'MiB', 'GiB', 'TiB'][unit]}`;
  };
  document.documentElement.lang = locale;
  document.documentElement.dir = locale === 'ar' ? 'rtl' : 'ltr';
  document.title = `${copy('title')} · Homedroid`;
  document.querySelectorAll('[data-copy]').forEach(node => { node.textContent = copy(node.dataset.copy); });

  if (!window.RTCPeerConnection) { status('unsupported', true); return; }
  let invited = invitationPattern.exec(location.hash);
  const hasFragment = location.hash.length > 0;
  if (hasFragment) history.replaceState(null, '', location.pathname);
  if (invited && !window.isSecureContext) { status('https', true); return; }
  if (hasFragment) status(invited ? 'inviteReceived' : 'expired', !invited);
  show('join', Boolean(invited));
  const useLobby = !invited;
  const agent = navigator.userAgent;
  const kind = /iPad|Tablet/i.test(agent) || /Android/i.test(agent) && !/Mobile/i.test(agent) ? 'tablet' :
    /Android|iPhone|Mobile/i.test(agent) ? 'phone' : /Macintosh|Windows|Linux|CrOS/i.test(agent) ? 'computer' : 'browser';
  const deviceName = (id, type) => copy(type, {code: id.slice(0, 6).toUpperCase()});
  let lobby;
  let lobbyTimer;
  let lobbyStopped = false;
  let lobbyDenied = false;
  let pickingPeer = false;
  let previousPeers;
  let lastRoom;

  let session;
  let saveInProgress = false;
  let sendInProgress = false;
  let previousDownload;
  let scheduled = false;
  let outSummary;
  let inSummary;

  const setMeter = (barId, detailId, file, state) => {
    const bar = byId(barId);
    bar.max = Math.max(1, file.size);
    bar.value = file.size ? file.bytes : Number(state === 'sent' || state === 'ready' || state === 'saved');
    bar.setAttribute('aria-label', file.name);
    const rate = file.start ? file.bytes / Math.max(.1, (performance.now() - file.start) / 1000) : 0;
    text(detailId, state ? copy(state) : copy('progress', {bytes: formatBytes(file.bytes), total: formatBytes(file.size), rate: formatBytes(rate)}));
  };
  function render() {
    scheduled = false;
    const pipe = session?.pipe;
    show('lobby', useLobby && !lobbyDenied && !session);
    show('lanHttp', Boolean(lobby) && !window.isSecureContext);
    show('create', window.isSecureContext && !session && (lobbyDenied || !useLobby && !invited));
    byId('peerList').querySelectorAll('button').forEach(button => {
      button.disabled = pickingPeer || button.dataset.busy === 'true';
    });
    const incoming = pipe?.incoming;
    const outgoing = pipe?.outgoing;
    show('transfers', Boolean(pipe || previousDownload));
    show('sendPanel', Boolean(pipe));
    show('incoming', Boolean(incoming || inSummary && (pipe || previousDownload)));
    show('outgoing', Boolean(outgoing || outSummary));
    show('downloadBlock', Boolean(previousDownload));
    byId('files').disabled = sendInProgress;
    byId('send').disabled = sendInProgress || !byId('files').files.length;
    if (outgoing || outSummary) {
      const file = outgoing || outSummary.file;
      text('outName', file.name);
      setMeter('outProgress', 'outDetail', file, outgoing ? (outgoing.state === 'sending' ? null : outgoing.state) : outSummary.state);
    }
    if (incoming || inSummary) {
      const file = incoming || inSummary.file;
      text('inName', file.name);
      const offered = incoming && !incoming.sink;
      show('inProgress', !offered);
      show('respond', Boolean(offered));
      const tooLarge = !window.showSaveFilePicker && file.size > memoryLimit;
      byId('accept').disabled = saveInProgress || Boolean(previousDownload) || tooLarge;
      byId('decline').disabled = saveInProgress;
      if (offered) text('inDetail', tooLarge ? copy('tooLarge', {limit: formatBytes(memoryLimit)}) : previousDownload ? copy('downloadFirst') : formatBytes(file.size));
      else setMeter('inProgress', 'inDetail', file, incoming ? null : inSummary.state);
    }
  }
  function redraw() {
    if (!scheduled) { scheduled = true; requestAnimationFrame(render); }
  }

  function stop(reason) {
    const current = session;
    session = null;
    if (current) {
      clearTimeout(current.timer);
      clearTimeout(current.disconnectTimer);
      current.controller.abort();
      if (current.identity && (current.lan || !current.pipe)) {
        lastRoom = current.identity.room;
        signalRequest('leave', current.identity, {keepalive: true}).catch(() => {});
      }
      current.pipe?.close();
      current.peer?.close();
    }
    show('invitation', false);
    show('disconnect', false);
    show('join', false);
    show('dashboard', reason === 'signIn');
    byId('inviteLink').value = '';
    byId('create').disabled = false;
    if (reason) status(reason, reason !== 'closed');
    redraw();
  }

  function setupPeer(current) {
    const peer = current.peer = new RTCPeerConnection({iceServers: []});
    const fail = key => { if (session === current) stop(key); };
    peer.addEventListener('connectionstatechange', () => {
      clearTimeout(current.disconnectTimer);
      if (peer.connectionState === 'failed') fail(current.pipe ? 'protocol' : 'noPath');
      if (peer.connectionState === 'disconnected') current.disconnectTimer = setTimeout(() => fail('protocol'), 20000);
    });
    const addChannel = channel => {
      if (current.channel) { channel.close(); return; }
      current.channel = channel;
      channel.addEventListener('error', () => { if (!current.pipe) fail('noPath'); });
      channel.addEventListener('close', () => { if (!current.pipe) fail('noPath'); });
      const open = () => {
        if (session !== current) return;
        try {
          current.pipe = new FilePipe(channel, peer.sctp?.maxMessageSize, (event, file, blob) => {
            if (session !== current) return;
            if (event === 'closed') return stop(file);
            if (event === 'offer') inSummary = null;
            if (event === 'received') {
              inSummary = {file, state: blob ? 'ready' : 'saved'};
              if (blob) {
                previousDownload = URL.createObjectURL(blob);
                byId('download').href = previousDownload;
                byId('download').download = file.name;
                text('download', copy('download', {name: file.name}));
              }
              announce(inSummary.state);
            }
            redraw();
          });
        } catch (e) { fail('noPath'); return; }
        clearTimeout(current.timer);
        show('invitation', false);
        byId('inviteLink').value = '';
        announce();
        if (current.other) {
          const name = deviceName(current.other.id, current.other.kind);
          text('status', copy('connectedTo', {name}));
        } else status('connected');
        redraw();
      };
      if (channel.readyState === 'open') open();
      else channel.addEventListener('open', open, {once: true});
    };
    if (current.host) addChannel(peer.createDataChannel(channelName, {ordered: true}));
    else peer.addEventListener('datachannel', e => addChannel(e.channel));
    return peer;
  }

  function renderPeers(peers) {
    const note = peers.length ? '' : copy('none');
    if (byId('discoveryStatus').textContent !== note) text('discoveryStatus', note);
    const signature = JSON.stringify(peers);
    if (signature === previousPeers) return;
    previousPeers = signature;
    const buttons = peers.map(peer => {
      const name = deviceName(peer.id, peer.kind);
      const button = document.createElement('button');
      button.type = 'button';
      button.textContent = name;
      button.setAttribute('aria-label', copy(peer.busy ? 'busyPeer' : 'choosePeer', {name}));
      button.dataset.busy = String(peer.busy);
      button.disabled = peer.busy || pickingPeer;
      button.onclick = async () => {
        if (!lobby || session || pickingPeer) return;
        pickingPeer = true;
        redraw();
        try {
          const connection = await signalRequest('connect', {...lobby, peer: peer.id});
          if (!lobbyStopped) pair(connection.host, connection);
        } catch (e) {
          const reason = e.message === 'expired' ? 'peerLeft' : e.message;
          status(Object.hasOwn(shareCopy[locale], reason) ? reason : 'offline', true);
        } finally {
          pickingPeer = false;
          redraw();
        }
      };
      return button;
    });
    byId('peerList').replaceChildren(...buttons);
  }

  async function refreshLobby() {
    if (lobbyStopped) return;
    try {
      if (!lobby && session) return;
      if (!lobby) {
        const identity = await signalRequest('enter', {kind});
        if (lobbyStopped) {
          signalRequest('depart', identity, {keepalive: true}).catch(() => {});
          return;
        }
        lobby = identity;
        text('deviceName', copy('thisDevice', {name: deviceName(lobby.device, kind)}));
      }
      const result = await signalRequest('devices', lobby);
      if (lobbyStopped) return;
      renderPeers(result.peers);
      if (!session && result.connection && result.connection.room !== lastRoom) pair(result.connection.host, result.connection);
    } catch (e) {
      if (e.message === 'lanOnly') {
        lobbyDenied = true;
        status('lanOnly', true);
      } else if (e.message === 'expired') {
        lobby = null;
        if (!session) renderPeers([]);
      } else if (!session) {
        renderPeers([]);
        text('discoveryStatus', copy('offline'));
      }
    } finally {
      redraw();
      if (!lobbyStopped && !lobbyDenied) lobbyTimer = setTimeout(refreshLobby, 1600);
    }
  }

  async function pair(host, connection) {
    if (session) return;
    const current = session = {host, lan: Boolean(connection), other: connection?.peer, controller: new AbortController()};
    const request = (action, body) => signalRequest(action, body, {signal: current.controller.signal});
    const startDeadline = () => { current.timer = setTimeout(() => { if (session === current && !current.pipe) stop('noPath'); }, 45000); };
    byId('create').disabled = true;
    show('join', false);
    show('create', false);
    show('dashboard', false);
    show('disconnect', true);
    status('connecting');
    redraw();
    try {
      if (connection) {
        current.identity = {room: connection.room, token: connection.token};
        startDeadline();
      } else if (host) {
        const {room, token, invite} = await request('create');
        current.identity = {room, token};
        if (session !== current) return;
        byId('inviteLink').value = `${location.origin}/share/#join=${room}.${invite}`;
        show('invitation', true);
        status('inviteReady');
      } else {
        const [, room, invite] = invited;
        invited = null;
        const {token} = await request('join', {room, token: invite});
        current.identity = {room, token};
        startDeadline();
      }
      if (session !== current) return;
      const peer = setupPeer(current);
      if (host) {
        const description = await gatheredDescription(peer, await peer.createOffer());
        await request('signal', {...current.identity, description});
      }
      while (session === current && !current.pipe) {
        const result = await request('poll', current.identity);
        if (session !== current || current.pipe) return;
        if (result.closed) { stop('closed'); return; }
        if (host && result.joined && !current.timer) {
          show('invitation', false);
          byId('inviteLink').value = '';
          status('connecting');
          startDeadline();
        }
        if (result.description) {
          await peer.setRemoteDescription(result.description);
          if (!host) {
            const description = await gatheredDescription(peer, await peer.createAnswer());
            await request('signal', {...current.identity, description});
          }
          return;
        }
        await new Promise(resolve => setTimeout(resolve, result.joined ? 350 : 850));
      }
    } catch (e) {
      if (session === current && !current.pipe) stop(Object.hasOwn(shareCopy[locale], e.message) ? e.message : 'noPath');
    }
  }

  byId('create').onclick = () => pair(true);
  byId('join').onclick = () => pair(false);
  byId('disconnect').onclick = () => stop('closed');
  byId('copy').onclick = async () => {
    const field = byId('inviteLink');
    try { await navigator.clipboard.writeText(field.value); status('copied'); }
    catch (e) { field.focus(); field.select(); status('copyManually'); }
  };
  byId('files').onchange = redraw;
  byId('send').onclick = async () => {
    const pipe = session?.pipe;
    if (!pipe || sendInProgress) return;
    const files = Array.from(byId('files').files);
    sendInProgress = true;
    announce();
    try {
      for (const source of files) {
        const result = await pipe.send(source);
        if (session?.pipe !== pipe) return;
        outSummary = {file: {name: safeFileName(source.name), size: source.size, bytes: result === 'sent' ? source.size : 0}, state: result};
        announce(result);
      }
      byId('files').value = '';
    } finally {
      sendInProgress = false;
      redraw();
    }
  };
  byId('accept').onclick = async () => {
    const pipe = session?.pipe;
    const file = pipe?.incoming;
    if (!file || saveInProgress || previousDownload) return;
    saveInProgress = true;
    announce();
    redraw();
    try {
      let sink;
      if (window.showSaveFilePicker) {
        const handle = await window.showSaveFilePicker({suggestedName: file.name});
        const writer = await handle.createWritable();
        sink = {write: data => writer.write(data), finish: () => writer.close(), abort: () => writer.abort()};
      } else {
        if (file.size > memoryLimit) return;
        sink = memorySink();
      }
      if (!pipe.accept(file, sink)) await sink.abort();
    } catch (e) {
      if (e.name !== 'AbortError' && session?.pipe === pipe) announce('saveError', true);
    } finally {
      saveInProgress = false;
      redraw();
    }
  };
  byId('decline').onclick = () => session?.pipe?.decline(session.pipe.incoming);
  byId('download').onclick = () => {
    const url = previousDownload;
    setTimeout(() => {
      if (url !== previousDownload) return;
      URL.revokeObjectURL(url);
      previousDownload = null;
      byId('download').removeAttribute('href');
      inSummary = null;
      redraw();
    }, 1000);
  };
  const startLobby = () => {
    lobbyStopped = false;
    if (!useLobby || lobbyDenied) return;
    text('discoveryStatus', copy('looking'));
    previousPeers = null;
    refreshLobby();
  };
  window.addEventListener('pagehide', () => {
    lobbyStopped = true;
    clearTimeout(lobbyTimer);
    stop('closed');
    if (lobby) signalRequest('depart', lobby, {keepalive: true}).catch(() => {});
    lobby = null;
  });
  window.addEventListener('pageshow', event => { if (event.persisted) startLobby(); });
  render();
  startLobby();
}

if (typeof document !== 'undefined') directShare();
