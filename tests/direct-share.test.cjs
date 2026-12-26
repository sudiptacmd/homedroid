'use strict';

const {test} = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');

const assets = join(__dirname, '../app/src/main/assets');
const implementation = readFileSync(join(assets, 'direct-share.js'), 'utf8');
const {FilePipe, channelName, creditWindow, memorySink, batchSink, shareCopy, safeFileName, validFileOffer, invitationPattern} = vm.runInNewContext(
  implementation + '\n({FilePipe, channelName, creditWindow, memorySink, batchSink, shareCopy, safeFileName, validFileOffer, invitationPattern})',
  {ArrayBuffer, Blob, performance},
);

class Channel extends EventTarget {
  label = channelName;
  ordered = true;
  bufferedAmount = 0;
  sentBytes = 0;
  maxChunk = 0;
  send(data) {
    if (data instanceof ArrayBuffer) {
      this.sentBytes += data.byteLength;
      this.maxChunk = Math.max(this.maxChunk, data.byteLength);
    }
    setImmediate(() => this.peer.dispatchEvent(new MessageEvent('message', {data})));
  }
  close() { this.dispatchEvent(new Event('close')); }
}

function connect(onReceiverEvent) {
  const senderChannel = new Channel(), receiverChannel = new Channel();
  senderChannel.peer = receiverChannel;
  receiverChannel.peer = senderChannel;
  const sender = new FilePipe(senderChannel, 32768, () => {});
  const receiver = new FilePipe(receiverChannel, 32768, onReceiverEvent);
  return {sender, receiver, senderChannel};
}

const nextTurn = () => new Promise(resolve => setImmediate(resolve));

function namedFile(bytes, name = 'transfer.bin') {
  return Object.assign(new Blob([bytes]), {name});
}

test('direct share catalogues match, including interpolation and page labels', () => {
  const {en, ...translations} = shareCopy;
  assert.deepEqual(Object.keys(translations).sort(), ['ar', 'de', 'pt-BR', 'ru', 'zh-CN']);
  for (const copy of Object.values(translations)) {
    assert.deepEqual(Object.keys(copy).sort(), Object.keys(en).sort());
    for (const key of Object.keys(en)) {
      assert.ok(copy[key].trim());
      assert.deepEqual(copy[key].match(/\{\w+\}/g)?.sort(), en[key].match(/\{\w+\}/g)?.sort());
    }
  }
  const html = readFileSync(join(assets, 'direct-share.html'), 'utf8');
  for (const [, key] of html.matchAll(/data-copy="([^"]+)"/g)) assert.ok(en[key], key);
  const dashboard = readFileSync(join(assets, 'dashboard.html'), 'utf8');
  assert.match(dashboard, /id="directShareLink" href="\/share\/"/);
});

test('file offers and invitation fragments reject malformed values', () => {
  assert.equal(safeFileName('../\\bad\x00\u202e.txt'), '..__bad__.txt');
  assert.equal(safeFileName('..'), 'file');
  assert.equal(validFileOffer({name: 'file', size: 0}), true);
  for (const size of [-1, 1.5, '1', Infinity, Number.MAX_SAFE_INTEGER + 1]) {
    assert.equal(validFileOffer({name: 'file', size}), false);
  }
  assert.ok(invitationPattern.test(`#join=${'a'.repeat(32)}.${'b'.repeat(64)}`));
  assert.ok(!invitationPattern.test(`#join=${'a'.repeat(32)}.${'b'.repeat(63)}`));
  assert.ok(!invitationPattern.test(`#join=${'a'.repeat(32)}.${'b'.repeat(64)}&other=true`));
});

test('direct transfer requires explicit acceptance and finishes after receiver saves', {timeout: 5000}, async () => {
  let offer, received, finish;
  const receiverCanFinish = new Promise(resolve => { finish = resolve; });
  const {sender, receiver, senderChannel} = connect((event, file, blob) => {
    if (event === 'offer') offer = file;
    if (event === 'received') received = blob;
  });
  const bytes = Buffer.alloc(creditWindow + 65537, 187);
  const transfer = sender.send(namedFile(bytes));
  await nextTurn();
  assert.equal(offer.size, bytes.byteLength);
  assert.equal(senderChannel.sentBytes, 0);
  const sink = memorySink();
  receiver.accept(offer, {...sink, finish: async () => { await receiverCanFinish; return sink.finish(); }});
  while (sender.outgoing?.state !== 'finishing') await nextTurn();
  assert.equal(received, undefined);
  finish();
  assert.equal(await transfer, 'sent');
  assert.equal(senderChannel.maxChunk, 32768);
  assert.deepEqual(Buffer.from(await received.arrayBuffer()), bytes);
});

test('receiver byte credits stop a sender when writes are slow', {timeout: 5000}, async () => {
  const {sender, receiver, senderChannel} = connect((event, file) => {
    if (event !== 'offer') return;
    receiver.accept(file, {write: () => writerCanProceed, finish() {}, abort() {}});
  });
  let resume;
  const writerCanProceed = new Promise(resolve => { resume = resolve; });
  const transfer = sender.send(namedFile(Buffer.alloc(creditWindow * 2)));
  while (senderChannel.sentBytes < creditWindow) await nextTurn();
  await nextTurn();
  assert.equal(senderChannel.sentBytes, creditWindow);
  assert.equal(receiver.incoming.bytes, 0);
  resume();
  assert.equal(await transfer, 'sent');
});

test('one acceptance receives the entire batch, including empty files and duplicate names', {timeout: 5000}, async () => {
  let offer, result, offerCount = 0;
  const {sender, receiver, senderChannel} = connect((event, file, value) => {
    if (event === 'offer') { offer = file; offerCount++; }
    if (event === 'received') result = value;
  });
  const bytes = Buffer.alloc(creditWindow + 23, 42);
  const transfer = sender.send([namedFile(''), namedFile(bytes), namedFile('last'), namedFile('')]);
  await nextTurn();
  assert.equal(offer.entries.length, 4);
  assert.equal(offer.size, bytes.length + 4);
  assert.equal(senderChannel.sentBytes, 0);
  receiver.accept(offer, batchSink(offer.entries, memorySink));
  assert.equal(await transfer, 'sent');
  assert.equal(offerCount, 1);
  assert.deepEqual(Array.from(result.files, file => file.size), [0, bytes.length, 4, 0]);
  assert.deepEqual(Buffer.from(await result.files[1].arrayBuffer()), bytes);
  assert.equal(await result.files[2].text(), 'last');
});

test('binary data cannot cross an accepted file boundary in a batch', {timeout: 5000}, async () => {
  let writes = 0;
  const {receiver, senderChannel} = connect((event, file) => {
    if (event === 'offer') receiver.accept(file, {write() { writes++; }, abort() {}});
  });
  senderChannel.send(JSON.stringify({type: 'batch', id: 1, entries: [{name: 'one', size: 1}, {name: 'two', size: 2}]}));
  await nextTurn();
  senderChannel.send(new ArrayBuffer(2));
  await nextTurn();
  assert.equal(receiver.closed, true);
  assert.equal(writes, 0);
});

test('declined files send no bytes, and a subsequent empty file can finish', {timeout: 5000}, async () => {
  let nextOffer;
  let received;
  const {sender, receiver, senderChannel} = connect((event, file, blob) => {
    if (event === 'offer') nextOffer(file);
    if (event === 'received') received = blob;
  });
  nextOffer = file => receiver.decline(file);
  assert.equal(await sender.send(namedFile('sensitive')), 'declined');
  assert.equal(senderChannel.sentBytes, 0);
  nextOffer = file => receiver.accept(file, memorySink());
  assert.equal(await sender.send(namedFile('')), 'sent');
  assert.equal(received.size, 0);
});

test('unsolicited bytes and truncated transfers close and discard the partial file', {timeout: 5000}, async () => {
  let aborted = false;
  const {receiver, senderChannel} = connect((event, file) => {
    if (event === 'offer') receiver.accept(file, {write() {}, finish() {}, abort() { aborted = true; }});
  });
  senderChannel.send(JSON.stringify({type: 'file', id: 1, size: 3, name: 'three.bin'}));
  senderChannel.send(new ArrayBuffer(2));
  senderChannel.send(JSON.stringify({type: 'done', id: 1}));
  await nextTurn();
  await nextTurn();
  assert.equal(receiver.closed, true);
  assert.equal(aborted, true);
  const second = connect(() => {});
  second.senderChannel.send(new ArrayBuffer(2));
  await nextTurn();
  assert.equal(second.receiver.closed, true);
});
