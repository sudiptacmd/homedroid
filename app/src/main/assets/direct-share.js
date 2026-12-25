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
    sendTitle: 'Send files', receiveTitle: 'Incoming transfer', choose: 'Choose files', send: 'Send',
    batchName: '{count} files', selectionLimit: 'Choose up to {limit} files per transfer.',
    accept: 'Accept', decline: 'Decline', download: 'Download {name}',
    awaiting: 'Waiting for the other device to accept…', finishing: 'Waiting for the other device to finish saving…',
    sent: 'Received by the other device.', declined: 'The other device declined the transfer.',
    saved: 'Transfer saved.', ready: 'Transfer received and ready to download.', clearDownloads: 'Clear downloads',
    downloadFirst: 'Clear the previous downloads when you are done saving them.',
    tooLarge: 'To receive more than {limit}, open Direct Share at a trusted HTTPS address in a browser with disk storage.',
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
    sendTitle: 'Enviar arquivos', receiveTitle: 'Transferência a receber', choose: 'Escolher arquivos', send: 'Enviar',
    batchName: '{count} arquivos', selectionLimit: 'Escolha até {limit} arquivos por transferência.',
    accept: 'Aceitar', decline: 'Recusar', download: 'Baixar {name}',
    awaiting: 'Aguardando a confirmação do outro dispositivo…', finishing: 'Aguardando o outro dispositivo terminar de salvar…',
    sent: 'Recebido pelo outro dispositivo.', declined: 'O outro dispositivo recusou a transferência.',
    saved: 'Transferência salva.', ready: 'Transferência recebida e pronta para baixar.', clearDownloads: 'Limpar downloads',
    downloadFirst: 'Limpe os downloads anteriores quando terminar de salvá-los.',
    tooLarge: 'Para receber mais de {limit}, abra o compartilhamento direto em um endereço HTTPS confiável, em um navegador com armazenamento em disco.',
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
    sendTitle: 'إرسال ملفات', receiveTitle: 'نقل وارد', choose: 'اختيار ملفات', send: 'إرسال',
    batchName: 'عدد الملفات: {count}', selectionLimit: 'اختر ما يصل إلى {limit} ملفًا لكل عملية نقل.',
    accept: 'قبول', decline: 'رفض', download: 'تنزيل {name}',
    awaiting: 'بانتظار قبول الجهاز الآخر…', finishing: 'بانتظار انتهاء الجهاز الآخر من الحفظ…',
    sent: 'اكتمل الاستلام على الجهاز الآخر.', declined: 'رفض الجهاز الآخر عملية النقل.',
    saved: 'تم الحفظ.', ready: 'المحتوى المستلَم جاهز للتنزيل.', clearDownloads: 'مسح قائمة التنزيلات',
    downloadFirst: 'امسح قائمة التنزيلات السابقة بعد الانتهاء من الحفظ.',
    tooLarge: 'لاستقبال أكثر من {limit}، افتح المشاركة المباشرة عبر عنوان HTTPS موثوق في متصفح يتيح التخزين على القرص.',
    saveError: 'تعذّر فتح الملف الوجهة. اختر موقعًا آخر وحاول مجددًا.',
    progress: '{bytes} من {total} · {rate}/ث',
  },
  ru: {
    title: 'Прямой обмен',
    lead: 'Откройте эту страницу на обоих устройствах и выберите, кому отправлять.',
    devices: 'Доступные устройства', thisDevice: 'Это устройство: {name}',
    looking: 'Ищем устройства…', none: 'Откройте «Прямой обмен» на другом устройстве этой сети.',
    busyPeer: '{name} занят', choosePeer: 'Подключиться к {name}', peerLeft: 'Устройство занято или отключилось. Попробуйте ещё раз.',
    computer: 'Компьютер {code}', phone: 'Телефон {code}', tablet: 'Планшет {code}', browser: 'Браузер {code}',
    lanHttp: 'Файлы шифруются при передаче. На этой HTTP-странице нельзя проверить подлинность устройств. Используйте её в сети, которой доверяете.',
    lanOnly: 'Откройте один и тот же адрес «Прямого обмена» на обоих устройствах локальной сети.',
    create: 'Создать приглашение', join: 'Присоединиться к передаче', disconnect: 'Отключиться', dashboard: 'Открыть панель',
    inviteLabel: 'Одноразовая ссылка-приглашение', copy: 'Скопировать ссылку', copied: 'Приглашение скопировано.',
    copyManually: 'Выделите и скопируйте ссылку-приглашение.',
    https: 'Откройте эту страницу по доверенному HTTPS-адресу. Используйте свой HTTPS-прокси или включите приватный HTTPS-адрес панели через Tailscale.',
    unsupported: 'Этот браузер не поддерживает прямую передачу файлов. Попробуйте современный браузер.',
    signIn: 'Войдите в панель на этом адресе, затем вернитесь и создайте приглашение.',
    inviteReady: 'Отправьте эту ссылку только на другое устройство. Она действует пять минут.',
    inviteReceived: 'Примите это приглашение, чтобы подключиться к другому браузеру.',
    expired: 'Это приглашение истекло или уже использовано. Запросите новую ссылку.',
    busy: 'Открыто слишком много приглашений. Дождитесь, когда одно истечёт, и попробуйте снова.',
    connecting: 'Ищем прямой путь между устройствами…',
    connected: 'Активно прямое шифрованное соединение.', connectedTo: 'Соединено с {name}.',
    noPath: 'Прямое соединение установить не удалось. Проверьте, что оба устройства в одной сети и видят друг друга.',
    closed: 'Соединение закрыто.',
    offline: 'Не удалось связаться с Homedroid, чтобы завершить сопряжение. Создайте новое приглашение.',
    protocol: 'Передача прервалась. Переподключитесь и попробуйте снова.',
    sendTitle: 'Отправить файлы', receiveTitle: 'Входящая передача', choose: 'Выбрать файлы', send: 'Отправить',
    batchName: '{count} файлов', selectionLimit: 'За одну передачу можно выбрать до {limit} файлов.',
    accept: 'Принять', decline: 'Отклонить', download: 'Скачать {name}',
    awaiting: 'Ждём, пока другое устройство примет…', finishing: 'Ждём, пока другое устройство сохранит…',
    sent: 'Получено другим устройством.', declined: 'Другое устройство отклонило передачу.',
    saved: 'Передача сохранена.', ready: 'Передача получена и готова к скачиванию.', clearDownloads: 'Очистить загрузки',
    downloadFirst: 'Очистите прежние загрузки, когда закончите сохранение.',
    tooLarge: 'Чтобы принимать больше {limit}, откройте «Прямой обмен» по доверенному HTTPS-адресу в браузере с дисковым хранилищем.',
    saveError: 'Не удалось открыть файл назначения. Выберите другое место и попробуйте снова.',
    progress: '{bytes} из {total} · {rate}/с',
  },
  de: {
    title: "Direktfreigabe",
    lead: "Öffne diese Seite auf beiden Geräten und wähle dann den Empfänger.",
    devices: "Verfügbare Geräte",
    thisDevice: "Dieses Gerät: {name}",
    looking: "Suche nach Geräten…",
    none: "Öffne die Direktfreigabe auf einem anderen Gerät in diesem Netzwerk.",
    busyPeer: "{name} ist beschäftigt",
    choosePeer: "Mit {name} verbinden",
    peerLeft: "Das Gerät ist beschäftigt oder nicht mehr da. Versuche es erneut.",
    computer: "Computer {code}",
    phone: "Handy {code}",
    tablet: "Tablet {code}",
    browser: "Browser {code}",
    lanHttp: "Dateien werden verschlüsselt übertragen. Auf dieser HTTP-Seite lässt sich die Identität des Geräts nicht prüfen. Nutze sie nur in einem Netzwerk, dem du vertraust.",
    lanOnly: "Öffne auf beiden Geräten aus dem lokalen Netzwerk dieselbe Adresse der Direktfreigabe.",
    create: "Einladung erstellen",
    join: "Übertragung beitreten",
    disconnect: "Trennen",
    dashboard: "Dashboard öffnen",
    inviteLabel: "Einmaliger Einladungslink",
    copy: "Link kopieren",
    copied: "Einladung kopiert.",
    copyManually: "Markiere den Einladungslink und kopiere ihn.",
    https: "Öffne diese Seite über eine vertrauenswürdige HTTPS-Adresse. Nutze deinen vorhandenen HTTPS-Reverse-Proxy oder aktiviere mit Tailscale die private HTTPS-Adresse des Dashboards.",
    unsupported: "Dieser Browser unterstützt keine direkten Dateiübertragungen. Versuche einen aktuellen Browser.",
    signIn: "Melde dich unter dieser Adresse am Dashboard an und komm dann zurück, um eine Einladung zu erstellen.",
    inviteReady: "Sende diesen Link vertraulich an das andere Gerät. Er läuft in fünf Minuten ab.",
    inviteReceived: "Nimm diese Einladung an, um dich mit dem anderen Browser zu verbinden.",
    expired: "Diese Einladung ist abgelaufen oder wurde bereits verwendet. Bitte um einen neuen Link.",
    busy: "Es sind zu viele Einladungen offen. Warte, bis eine abläuft, und versuche es erneut.",
    connecting: "Suche einen direkten Weg zwischen den Geräten…",
    connected: "Direkte verschlüsselte Verbindung aktiv.",
    connectedTo: "Verbunden mit {name}.",
    noPath: "Es konnte keine direkte Verbindung hergestellt werden. Prüfe, ob beide Geräte im selben Netzwerk sind und sich erreichen können.",
    closed: "Verbindung geschlossen.",
    offline: "Homedroid war nicht erreichbar, um die Kopplung abzuschließen. Versuche eine neue Einladung.",
    protocol: "Die Übertragung wurde unterbrochen. Verbinde dich erneut, um es noch einmal zu versuchen.",
    sendTitle: "Dateien senden",
    receiveTitle: "Eingehende Übertragung",
    choose: "Dateien auswählen",
    send: "Senden",
    batchName: "{count} Dateien",
    selectionLimit: "Wähle höchstens {limit} Dateien pro Übertragung.",
    accept: "Annehmen",
    decline: "Ablehnen",
    download: "{name} herunterladen",
    awaiting: "Warte darauf, dass das andere Gerät annimmt…",
    finishing: "Warte, bis das andere Gerät fertig gespeichert hat…",
    sent: "Vom anderen Gerät empfangen.",
    declined: "Das andere Gerät hat die Übertragung abgelehnt.",
    saved: "Übertragung gespeichert.",
    ready: "Übertragung empfangen und bereit zum Herunterladen.",
    clearDownloads: "Downloads leeren",
    downloadFirst: "Leere die vorherigen Downloads, wenn du sie gespeichert hast.",
    tooLarge: "Um mehr als {limit} zu empfangen, öffne die Direktfreigabe über eine vertrauenswürdige HTTPS-Adresse in einem Browser mit Festplattenspeicher.",
    saveError: "Die Zieldatei konnte nicht geöffnet werden. Wähle einen anderen Speicherort und versuche es erneut.",
    progress: "{bytes} von {total} · {rate}/s",
  },
  es: {
    title: 'Direct Share',
    lead: 'Abre esta página en los dos dispositivos y elige a quién enviar.',
    devices: 'Dispositivos disponibles', thisDevice: 'Este dispositivo: {name}',
    looking: 'Buscando dispositivos…', none: 'Abre Direct Share en otro dispositivo de esta red.',
    busyPeer: '{name} está ocupado', choosePeer: 'Conectar con {name}', peerLeft: 'Ese dispositivo está ocupado o se ha ido. Vuelve a intentarlo.',
    computer: 'Ordenador {code}', phone: 'Teléfono {code}', tablet: 'Tableta {code}', browser: 'Navegador {code}',
    lanHttp: 'Los archivos se transfieren cifrados. En esta página HTTP no se puede verificar la identidad de los dispositivos. Úsala en una red de confianza.',
    lanOnly: 'Abre la misma dirección de Direct Share en los dos dispositivos desde la red local.',
    create: 'Crear invitación', join: 'Unirse a la transferencia', disconnect: 'Desconectar', dashboard: 'Abrir panel',
    inviteLabel: 'Enlace de invitación de un solo uso', copy: 'Copiar enlace', copied: 'Invitación copiada.',
    copyManually: 'Selecciona y copia el enlace de invitación.',
    https: 'Abre esta página en una dirección HTTPS de confianza. Usa tu proxy inverso HTTPS o activa la dirección HTTPS privada del panel con Tailscale.',
    unsupported: 'Este navegador no admite transferencias directas de archivos. Prueba con un navegador actual.',
    signIn: 'Inicia sesión en el panel en esta dirección y vuelve aquí para crear una invitación.',
    inviteReady: 'Envía este enlace en privado al otro dispositivo. Caduca en cinco minutos.',
    inviteReceived: 'Acepta esta invitación para conectarte con el otro navegador.',
    expired: 'Esta invitación ha caducado o ya se ha usado. Pide un enlace nuevo.',
    busy: 'Hay demasiadas invitaciones abiertas. Espera a que caduque alguna y vuelve a intentarlo.',
    connecting: 'Buscando una ruta directa entre los dispositivos…',
    connected: 'Conexión directa cifrada activa.', connectedTo: 'Conectado con {name}.',
    noPath: 'No se pudo establecer una conexión directa. Comprueba que los dos dispositivos están en la misma red y pueden comunicarse entre sí.',
    closed: 'Conexión cerrada.',
    offline: 'No se pudo contactar con Homedroid para terminar el emparejamiento. Prueba con una invitación nueva.',
    protocol: 'La transferencia se interrumpió. Vuelve a conectarte para intentarlo de nuevo.',
    sendTitle: 'Enviar archivos', receiveTitle: 'Transferencia entrante', choose: 'Elegir archivos', send: 'Enviar',
    batchName: '{count} archivos', selectionLimit: 'Elige hasta {limit} archivos por transferencia.',
    accept: 'Aceptar', decline: 'Rechazar', download: 'Descargar {name}',
    awaiting: 'Esperando a que el otro dispositivo acepte…', finishing: 'Esperando a que el otro dispositivo termine de guardar…',
    sent: 'Recibido por el otro dispositivo.', declined: 'El otro dispositivo rechazó la transferencia.',
    saved: 'Transferencia guardada.', ready: 'Transferencia recibida y lista para descargar.', clearDownloads: 'Vaciar descargas',
    downloadFirst: 'Vacía las descargas anteriores cuando termines de guardarlas.',
    tooLarge: 'Para recibir más de {limit}, abre Direct Share en una dirección HTTPS de confianza en un navegador con almacenamiento en disco.',
    saveError: 'No se pudo abrir el archivo de destino. Elige otra ubicación y vuelve a intentarlo.',
    progress: '{bytes} de {total} · {rate}/s',
  },
};

const channelName = 'homedroid-direct-share-v1';
const chunkBytes = 64 * 1024;
const queueBytes = 2 * 1024 * 1024;
const creditStep = 1024 * 1024;
const creditWindow = 4 * creditStep;
const memoryLimit = 128 * 1024 * 1024;
const maxFiles = 32;
const invitationPattern = /^#join=([a-f0-9]{32})\.([a-f0-9]{64})$/;

function safeFileName(name) {
  const cleaned = name.replace(/[\x00-\x1f\x7f/\\:*?"<>|\u202a-\u202e\u2066-\u2069]/g, '_').trim().replace(/[. ]+$/, '');
  return cleaned.slice(0, 240) || 'file';
}

function validFileOffer(message) {
  return message && typeof message.name === 'string' && message.name.length > 0 && message.name.length <= 240 &&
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

// Open and commit one destination at a time. Parts of an empty file never reach write().
function batchSink(entries, open, remove = async () => {}) {
  const files = [];
  let writer;
  async function advance(index) {
    while (files.length < index) {
      writer ||= await open(files.length);
      files.push(await writer.finish());
      writer = null;
    }
  }
  return {
    async write(part, index) {
      await advance(index);
      writer ||= await open(index);
      await writer.write(part);
    },
    async finish() {
      await advance(entries.length);
      return {files, remove};
    },
    async abort() {
      try { await writer?.abort(); } finally { await remove(); }
    },
  };
}

// Older Safari versions provide a disk writer through a worker's synchronous access handle.
async function workerWriter(directory, name) {
  const worker = new Worker('/share/app.js');
  let pending;
  const call = (type, fields = {}, transfer = []) => new Promise((resolve, reject) => {
    pending = {resolve, reject};
    worker.postMessage({type, ...fields}, transfer);
  });
  worker.onmessage = ({data}) => data ? pending.reject(new Error(data)) : pending.resolve();
  worker.onerror = () => pending.reject(new Error('Storage worker failed'));
  try { await call('open', {directory, name}); }
  catch (e) { worker.terminate(); throw e; }
  return {
    write: data => call('write', {data}, [data]),
    async close() { try { await call('close'); } finally { worker.terminate(); } },
    abort: () => worker.terminate(),
  };
}

async function diskSink(entries) {
  const root = await navigator.storage.getDirectory();
  const area = await root.getDirectoryHandle('homedroid-direct-share', {create: true});
  const now = Date.now();
  for await (const name of area.keys()) {
    if (/^\d+-/.test(name) && now - Number(name.split('-')[0]) > 7 * 24 * 3600_000) {
      await area.removeEntry(name, {recursive: true}).catch(() => {});
    }
  }
  const dirName = `${now}-${crypto.randomUUID()}`;
  const directory = await area.getDirectoryHandle(dirName, {create: true});
  const remove = () => area.removeEntry(dirName, {recursive: true}).catch(() => {});
  return batchSink(entries, async index => {
    const name = String(index);
    const handle = await directory.getFileHandle(name, {create: true});
    const writer = handle.createWritable
      ? await handle.createWritable()
      : await workerWriter(dirName, name);
    return {
      write: data => writer.write(data),
      async finish() {
        await writer.close();
        return handle.getFile();
      },
      abort: () => writer.abort(),
    };
  }, remove);
}

function storageWorker() {
  let handle;
  let offset = 0;
  self.onmessage = async ({data: {type, directory, name, data}}) => {
    try {
      if (type === 'open') {
        const root = await navigator.storage.getDirectory();
        const area = await root.getDirectoryHandle('homedroid-direct-share');
        const dir = await area.getDirectoryHandle(directory);
        const file = await dir.getFileHandle(name);
        handle = await file.createSyncAccessHandle();
      } else if (type === 'write') {
        const written = handle.write(data, {at: offset});
        if (written !== data.byteLength) throw new Error('Incomplete disk write');
        offset += written;
      } else if (type === 'close') {
        await handle.flush();
        await handle.close();
      }
      self.postMessage(null);
    } catch (e) { self.postMessage(e.name || 'StorageError'); }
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
      const bytes = data.byteLength;
      if (!incoming?.sink || !bytes || bytes > chunkBytes ||
          incoming.bytes + bytes > incoming.credit + creditWindow) throw new Error('Invalid file data');
      while (incoming.entries[incoming.index]?.size === incoming.entryBytes) {
        incoming.index++;
        incoming.entryBytes = 0;
      }
      const entry = incoming.entries[incoming.index];
      if (!entry || incoming.entryBytes + bytes > entry.size) throw new Error('Invalid file data');
      await incoming.sink.write(data, incoming.index);
      if (this.closed) return;
      incoming.bytes += bytes;
      incoming.entryBytes += bytes;
      if (incoming.bytes - incoming.credit >= creditStep) {
        incoming.credit = incoming.bytes;
        this.control('flow', incoming, {bytes: incoming.credit});
      }
      this.notify('progress');
      return;
    }
    if (typeof data !== 'string' || data.length > 64 * 1024) throw new Error('Invalid file control');
    const message = JSON.parse(data);
    const outgoing = this.outgoing;
    if (['file', 'batch'].includes(message?.type) && !incoming && message.id === this.lastIncomingId + 1) {
      const offered = message.type === 'file' ? [message] : message.entries;
      if (!Array.isArray(offered) || !offered.length || offered.length > maxFiles || !offered.every(validFileOffer)) {
        throw new Error('Invalid file offer');
      }
      const entries = offered.map(({name, size}) => ({name: safeFileName(name), size}));
      const size = entries.reduce((total, entry) => total + entry.size, 0);
      if (!Number.isSafeInteger(size)) throw new Error('Invalid transfer size');
      this.lastIncomingId = message.id;
      this.incoming = {id: message.id, entries, name: entries[0].name, size, bytes: 0, credit: 0, index: 0, entryBytes: 0};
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

  send(selected) {
    if (this.closed || this.outgoing) return Promise.resolve('protocol');
    const sources = Array.isArray(selected) ? selected : [selected];
    const entries = sources.map(source => ({name: safeFileName(source.name), size: source.size}));
    const size = entries.reduce((total, entry) => total + entry.size, 0);
    if (!entries.length || entries.length > maxFiles || !Number.isSafeInteger(size)) return Promise.resolve('protocol');
    const file = this.outgoing = {id: ++this.nextId, sources, entries, name: entries[0].name, size, bytes: 0, credit: 0, state: 'awaiting'};
    const done = new Promise(resolve => { file.resolve = resolve; });
    try {
      if (entries.length === 1) this.control('file', file, entries[0]);
      else this.control('batch', file, {entries});
      this.notify('progress');
    } catch (e) {
      this.close('protocol');
    }
    return done;
  }

  async pump(file) {
    for (const source of file.sources) {
      let offset = 0;
      while (!this.closed && offset < source.size) {
        const end = Math.min(offset + this.chunkSize, source.size);
        const bytes = end - offset;
        if (this.channel.bufferedAmount > queueBytes || file.bytes + bytes > file.credit + creditWindow) {
          await new Promise(resolve => { this.wake = resolve; });
          this.wake = null;
          continue;
        }
        const data = await source.slice(offset, end).arrayBuffer();
        if (this.closed) return;
        if (data.byteLength !== bytes) throw new Error('File changed during transfer');
        this.channel.send(data);
        offset = end;
        file.bytes += bytes;
        this.notify('progress');
      }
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
  const locale = /^pt(?:-|$)/i.test(navigator.language) ? 'pt-BR' : /^ar(?:-|$)/i.test(navigator.language) ? 'ar' : /^ru(?:-|$)/i.test(navigator.language) ? 'ru' : /^de(?:-|$)/i.test(navigator.language) ? 'de' : /^es(?:-|$)/i.test(navigator.language) ? 'es' : 'en';
  const copy = (key, values = {}) => shareCopy[locale][key].replace(/\{(\w+)\}/g, (_, name) => values[name]);
  const number = new Intl.NumberFormat(locale, {maximumFractionDigits: 1, numberingSystem: 'latn'});
  const byId = id => document.getElementById(id);
  const show = (id, visible) => { byId(id).hidden = !visible; };
  const text = (id, value) => { byId(id).textContent = value; };
  const status = (key, error = false) => {
    text('status', key ? copy(key) : '');
    byId('status').classList.toggle('error', error);
  };
  const announce = (key, error = false, values) => {
    text('note', key ? copy(key, values) : '');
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
  let downloads;
  let scheduled = false;
  let outSummary;
  let inSummary;
  const savePicker = window.showSaveFilePicker;
  const diskAvailable = Boolean(navigator.storage?.getDirectory);
  // A directory picker is optional. Saving a batch to private storage avoids overwriting
  // existing user files or prompting for an individual destination for each file.
  const canSave = file => diskAvailable || (file.entries.length === 1 && savePicker) || file.size <= memoryLimit;
  const transferName = file => file.entries.length === 1 ? file.name : copy('batchName', {count: file.entries.length});

  const setMeter = (barId, detailId, file, state) => {
    const bar = byId(barId);
    bar.max = Math.max(1, file.size);
    bar.value = file.size ? file.bytes : Number(state === 'sent' || state === 'ready' || state === 'saved');
    bar.setAttribute('aria-label', transferName(file));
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
    show('transfers', Boolean(pipe || downloads));
    show('sendPanel', Boolean(pipe));
    show('incoming', Boolean(incoming || inSummary && (pipe || downloads)));
    show('outgoing', Boolean(outgoing || outSummary));
    show('downloadBlock', Boolean(downloads));
    byId('files').disabled = sendInProgress;
    const selectedCount = byId('files').files.length;
    byId('send').disabled = sendInProgress || !selectedCount || selectedCount > maxFiles;
    if (outgoing || outSummary) {
      const file = outgoing || outSummary.file;
      text('outName', transferName(file));
      setMeter('outProgress', 'outDetail', file, outgoing ? (outgoing.state === 'sending' ? null : outgoing.state) : outSummary.state);
    }
    if (incoming || inSummary) {
      const file = incoming || inSummary.file;
      text('inName', transferName(file));
      const offered = incoming && !incoming.sink;
      show('inProgress', !offered);
      show('respond', Boolean(offered));
      show('inFiles', Boolean(offered && file.entries.length > 1));
      const tooLarge = !canSave(file);
      byId('accept').disabled = saveInProgress || Boolean(downloads) || tooLarge;
      byId('decline').disabled = saveInProgress;
      if (offered) text('inDetail', tooLarge ? copy('tooLarge', {limit: formatBytes(memoryLimit)}) : downloads ? copy('downloadFirst') : formatBytes(file.size));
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
          current.pipe = new FilePipe(channel, peer.sctp?.maxMessageSize, (event, file, result) => {
            if (session !== current) return;
            if (event === 'closed') return stop(file);
            if (event === 'offer') {
              inSummary = null;
              byId('inFiles').replaceChildren(...file.entries.map(entry => {
                const item = document.createElement('li');
                item.textContent = `${entry.name} · ${formatBytes(entry.size)}`;
                return item;
              }));
            }
            if (event === 'received') {
              inSummary = {file, state: result ? 'ready' : 'saved'};
              if (result) {
                const urls = result.files.map(blob => URL.createObjectURL(blob));
                downloads = {urls, remove: result.remove};
                byId('downloadList').replaceChildren(...urls.map((url, index) => {
                  const name = file.entries[index].name;
                  const link = document.createElement('a');
                  link.className = 'button primary';
                  link.href = url;
                  link.download = name;
                  link.textContent = copy('download', {name});
                  return link;
                }));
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
  byId('files').onchange = () => {
    announce(byId('files').files.length > maxFiles ? 'selectionLimit' : undefined, true, {limit: maxFiles});
    redraw();
  };
  byId('send').onclick = async () => {
    const pipe = session?.pipe;
    if (!pipe || sendInProgress) return;
    const files = Array.from(byId('files').files);
    if (!files.length || files.length > maxFiles) return;
    sendInProgress = true;
    announce();
    try {
      const done = pipe.send(files);
      const transfer = pipe.outgoing;
      const result = await done;
      if (session?.pipe !== pipe || !transfer) return;
      outSummary = {file: {entries: transfer.entries, name: transfer.name, size: transfer.size, bytes: transfer.bytes}, state: result};
      announce(result);
      byId('files').value = '';
    } finally {
      sendInProgress = false;
      redraw();
    }
  };
  byId('accept').onclick = async () => {
    const pipe = session?.pipe;
    const file = pipe?.incoming;
    if (!file || file.sink || saveInProgress || downloads || !canSave(file)) return;
    saveInProgress = true;
    announce();
    redraw();
    try {
      let sink;
      if (savePicker && file.entries.length === 1) {
        const handle = await window.showSaveFilePicker({suggestedName: file.name});
        const writer = await handle.createWritable();
        sink = {write: data => writer.write(data), finish: () => writer.close(), abort: () => writer.abort()};
      } else if (file.size > memoryLimit) {
        sink = await diskSink(file.entries);
      } else {
        sink = batchSink(file.entries, memorySink);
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
  function clearDownloads() {
    if (!downloads) return;
    downloads.urls.forEach(url => URL.revokeObjectURL(url));
    downloads.remove();
    downloads = null;
    byId('downloadList').replaceChildren();
    inSummary = null;
    redraw();
  }
  byId('clearDownloads').onclick = clearDownloads;
  const startLobby = () => {
    lobbyStopped = false;
    if (!useLobby || lobbyDenied) return;
    text('discoveryStatus', copy('looking'));
    previousPeers = null;
    refreshLobby();
  };
  window.addEventListener('pagehide', () => {
    clearDownloads();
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
else if (typeof self !== 'undefined') storageWorker();
