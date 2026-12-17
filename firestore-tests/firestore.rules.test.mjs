import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { after, before, beforeEach, describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment
} from '@firebase/rules-unit-testing';
import {
  collection,
  deleteDoc,
  deleteField,
  doc,
  getDoc,
  getDocs,
  query,
  setDoc,
  updateDoc,
  where
} from 'firebase/firestore';

const __dirname = dirname(fileURLToPath(import.meta.url));
const rulesPath = resolve(__dirname, '..', 'firestore.rules');
const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || '127.0.0.1:8085').split(':');

let testEnv;

before(async () => {
  testEnv = await initializeTestEnvironment({
    projectId: 'securechat-rules-test',
    firestore: {
      rules: readFileSync(rulesPath, 'utf8'),
      host: emulatorHost,
      port: Number(emulatorPortStr)
    }
  });
});

after(async () => {
  await testEnv?.cleanup();
});

beforeEach(async () => {
  await testEnv.clearFirestore();
});

describe('SecureChat Firestore Security Rules', () => {
  it('blocks all unauthenticated reads and writes', async () => {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await setDoc(doc(db, 'users', 'alice'), { displayName: 'Alice', publicKey: 'pub_a' });
      await setDoc(doc(db, 'users', 'alice', 'private', 'keyBackup'), { recoveryKeyBackup: 'vlt:v2:secret' });
      await setDoc(doc(db, 'chats', 'chat_ab'), { participants: ['alice', 'bob'] });
      await setDoc(doc(db, 'chats', 'chat_ab', 'messages', 'm1'), { senderId: 'alice', text: 'hi' });
    });

    const anonDb = testEnv.unauthenticatedContext().firestore();
    await assertFails(getDoc(doc(anonDb, 'users', 'alice')));
    await assertFails(getDocs(collection(anonDb, 'users')));
    await assertFails(getDoc(doc(anonDb, 'users', 'alice', 'private', 'keyBackup')));
    await assertFails(setDoc(doc(anonDb, 'users', 'eve'), { displayName: 'Eve' }));
    await assertFails(getDoc(doc(anonDb, 'chats', 'chat_ab')));
    await assertFails(getDoc(doc(anonDb, 'chats', 'chat_ab', 'messages', 'm1')));
  });

  it('allows owner-only writes on top-level profile and blocks key backup fields there', async () => {
    const aliceDb = testEnv.authenticatedContext('alice').firestore();
    const bobDb = testEnv.authenticatedContext('bob').firestore();

    // Owner cannot create profile with backup fields in /users/{uid}
    await assertFails(
      setDoc(doc(aliceDb, 'users', 'alice'), {
        displayName: 'Alice',
        publicKey: 'pub_a',
        recoveryKeyBackup: 'vlt:v2:bad'
      })
    );
    await assertFails(
      setDoc(doc(aliceDb, 'users', 'alice'), {
        displayName: 'Alice',
        keyVault: 'vlt:v1:legacy'
      })
    );

    // Valid profile create without backup fields succeeds
    await assertSucceeds(
      setDoc(doc(aliceDb, 'users', 'alice'), {
        displayName: 'Alice',
        publicKey: 'pub_a',
        status: 'online'
      })
    );

    // Authenticated directory reads succeed, cross-user writes fail
    await assertSucceeds(getDoc(doc(bobDb, 'users', 'alice')));
    await assertSucceeds(getDocs(collection(bobDb, 'users')));
    await assertFails(updateDoc(doc(bobDb, 'users', 'alice'), { displayName: 'Hacked' }));

    // Cannot smuggle recoveryKeyBackup via update
    await assertFails(updateDoc(doc(aliceDb, 'users', 'alice'), { recoveryKeyBackup: 'vlt:v2:leak' }));

    // Migrating away legacy top-level backup fields via deleteField succeeds
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await updateDoc(doc(ctx.firestore(), 'users', 'alice'), {
        keyVault: 'vlt:v1:old',
        keyVaults: { pub_a: 'vlt:v1:old' },
        recoveryKeyBackup: 'vlt:v2:old'
      });
    });
    await assertSucceeds(
      updateDoc(doc(aliceDb, 'users', 'alice'), {
        publicKey: 'pub_a_v2',
        keyVault: deleteField(),
        keyVaults: deleteField(),
        recoveryKeyBackup: deleteField()
      })
    );
  });

  it('allows only the owner to read or write /users/{uid}/private/keyBackup', async () => {
    const aliceDb = testEnv.authenticatedContext('alice').firestore();
    const bobDb = testEnv.authenticatedContext('bob').firestore();
    const charlieDb = testEnv.authenticatedContext('charlie').firestore();

    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), 'chats', 'chat_ab'), {
        participants: ['alice', 'bob']
      });
    });

    await assertSucceeds(
      setDoc(doc(aliceDb, 'users', 'alice', 'private', 'keyBackup'), {
        publicKey: 'pub_a_v2',
        recoveryKeyBackup: 'vlt:v2:salt:iv:cipher'
      })
    );
    const snap = await assertSucceeds(getDoc(doc(aliceDb, 'users', 'alice', 'private', 'keyBackup')));
    assert.equal(snap.data().recoveryKeyBackup, 'vlt:v2:salt:iv:cipher');

    // Even a chat participant (bob) and third party (charlie) cannot read, list, or modify alice's keyBackup
    await assertFails(getDoc(doc(bobDb, 'users', 'alice', 'private', 'keyBackup')));
    await assertFails(getDocs(collection(bobDb, 'users', 'alice', 'private')));
    await assertFails(setDoc(doc(bobDb, 'users', 'alice', 'private', 'keyBackup'), { recoveryKeyBackup: 'tamper' }));
    await assertFails(deleteDoc(doc(bobDb, 'users', 'alice', 'private', 'keyBackup')));
    await assertFails(getDoc(doc(charlieDb, 'users', 'alice', 'private', 'keyBackup')));
  });

  it('restricts chats, queries, messages, reactions, and typing to chat participants', async () => {
    const aliceDb = testEnv.authenticatedContext('alice').firestore();
    const bobDb = testEnv.authenticatedContext('bob').firestore();
    const charlieDb = testEnv.authenticatedContext('charlie').firestore();

    // Non-participant cannot create a chat between alice & bob
    await assertFails(
      setDoc(doc(charlieDb, 'chats', 'chat_ab'), {
        participants: ['alice', 'bob']
      })
    );

    // Participant creates 1-to-1 chat and posts initial message
    await assertSucceeds(
      setDoc(doc(aliceDb, 'chats', 'chat_ab'), {
        participants: ['alice', 'bob'],
        unreadCount: { alice: 0, bob: 1 }
      })
    );
    await assertSucceeds(
      setDoc(doc(aliceDb, 'chats', 'chat_ab', 'messages', 'm1'), {
        id: 'm1',
        senderId: 'alice',
        text: 'e2ee:v1:iv:cipher',
        status: 'sent'
      })
    );

    // Participant participant-scoped list query and message read succeed
    await assertSucceeds(
      getDocs(query(collection(bobDb, 'chats'), where('participants', 'array-contains', 'bob')))
    );
    await assertSucceeds(getDoc(doc(bobDb, 'chats', 'chat_ab')));
    await assertSucceeds(getDoc(doc(bobDb, 'chats', 'chat_ab', 'messages', 'm1')));

    // Non-participant (charlie) is blocked from reading/querying/writing chat, messages, and typing
    await assertFails(getDoc(doc(charlieDb, 'chats', 'chat_ab')));
    await assertFails(getDocs(collection(charlieDb, 'chats')));
    await assertFails(updateDoc(doc(charlieDb, 'chats', 'chat_ab'), { participants: ['alice', 'bob', 'charlie'] }));
    await assertFails(getDoc(doc(charlieDb, 'chats', 'chat_ab', 'messages', 'm1')));
    await assertFails(getDocs(collection(charlieDb, 'chats', 'chat_ab', 'messages')));
    await assertFails(
      setDoc(doc(charlieDb, 'chats', 'chat_ab', 'messages', 'm2'), {
        id: 'm2',
        senderId: 'charlie',
        text: 'intrusion'
      })
    );
    await assertFails(getDoc(doc(charlieDb, 'chats', 'chat_ab', 'typing', 'alice')));
    await assertFails(setDoc(doc(charlieDb, 'chats', 'chat_ab', 'typing', 'charlie'), { isTyping: true }));

    // Participant cannot spoof senderId or tamper with participants list
    await assertFails(
      setDoc(doc(bobDb, 'chats', 'chat_ab', 'messages', 'm_spoof'), {
        id: 'm_spoof',
        senderId: 'alice',
        text: 'spoofed'
      })
    );
    await assertFails(
      updateDoc(doc(aliceDb, 'chats', 'chat_ab'), {
        participants: ['alice', 'charlie']
      })
    );

    // Recipient marks message seen; sender cannot force seen or overwrite text; own-uid reactions allowed
    await assertSucceeds(updateDoc(doc(bobDb, 'chats', 'chat_ab', 'messages', 'm1'), { status: 'seen' }));
    await assertFails(updateDoc(doc(aliceDb, 'chats', 'chat_ab', 'messages', 'm1'), { text: 'edited' }));
    await assertSucceeds(
      updateDoc(doc(bobDb, 'chats', 'chat_ab', 'messages', 'm1'), { 'reactions.bob': 'e2ee:v1:rx' })
    );
    await assertFails(
      updateDoc(doc(aliceDb, 'chats', 'chat_ab', 'messages', 'm1'), { 'reactions.bob': 'tamper' })
    );
    await assertSucceeds(
      updateDoc(doc(bobDb, 'chats', 'chat_ab', 'messages', 'm1'), { 'reactions.bob': deleteField() })
    );

    // Typing indicators scoped to self inside chat
    await assertSucceeds(setDoc(doc(aliceDb, 'chats', 'chat_ab', 'typing', 'alice'), { isTyping: true }));
    await assertSucceeds(getDoc(doc(bobDb, 'chats', 'chat_ab', 'typing', 'alice')));
    await assertFails(setDoc(doc(bobDb, 'chats', 'chat_ab', 'typing', 'alice'), { isTyping: false }));
  });

  it('restricts call logs and private FCM tokens cleanly', async () => {
    const aliceDb = testEnv.authenticatedContext('alice').firestore();
    const bobDb = testEnv.authenticatedContext('bob').firestore();
    const charlieDb = testEnv.authenticatedContext('charlie').firestore();

    // Private FCM tokens live strictly in owner-only private subcollection
    await assertSucceeds(
      setDoc(doc(aliceDb, 'users', 'alice', 'private', 'fcm'), { token: 'fcm_alice_1', platform: 'android' })
    );
    await assertFails(getDoc(doc(bobDb, 'users', 'alice', 'private', 'fcm')));
    await assertFails(setDoc(doc(charlieDb, 'users', 'alice', 'private', 'fcm'), { token: 'bad' }));

    // Participants can create and read their own WebRTC call signaling records; non-participants and spoofing are denied
    await assertSucceeds(
      setDoc(doc(aliceDb, 'calls', 'call_1'), {
        id: 'call_1',
        participants: ['alice', 'bob'],
        callerId: 'alice',
        calleeId: 'bob',
        type: 'video',
        status: 'ringing',
        offer: { type: 'offer', sdp: 'v=0...' }
      })
    );
    await assertSucceeds(
      getDocs(query(collection(bobDb, 'calls'), where('participants', 'array-contains', 'bob')))
    );
    await assertSucceeds(
      updateDoc(doc(bobDb, 'calls', 'call_1'), {
        status: 'answered',
        answer: { type: 'answer', sdp: 'v=0...' }
      })
    );
    await assertSucceeds(
      setDoc(doc(aliceDb, 'calls', 'call_1', 'callerCandidates', 'c1'), { sdp: 'cand_a' })
    );
    await assertSucceeds(
      setDoc(doc(bobDb, 'calls', 'call_1', 'calleeCandidates', 'c2'), { sdp: 'cand_b' })
    );
    await assertSucceeds(getDocs(collection(bobDb, 'calls', 'call_1', 'callerCandidates')));
    await assertSucceeds(getDocs(collection(aliceDb, 'calls', 'call_1', 'calleeCandidates')));

    // Spoofing caller/callee candidates, altering participants, and non-participant access are denied
    await assertFails(setDoc(doc(bobDb, 'calls', 'call_1', 'callerCandidates', 'c_bad'), { sdp: 'bad' }));
    await assertFails(setDoc(doc(aliceDb, 'calls', 'call_1', 'calleeCandidates', 'c_bad'), { sdp: 'bad' }));
    await assertFails(getDoc(doc(charlieDb, 'calls', 'call_1')));
    await assertFails(getDocs(collection(charlieDb, 'calls', 'call_1', 'callerCandidates')));
    await assertFails(
      setDoc(doc(bobDb, 'calls', 'call_spoof'), {
        participants: ['alice', 'bob'],
        callerId: 'alice',
        calleeId: 'bob'
      })
    );
    await assertFails(updateDoc(doc(bobDb, 'calls', 'call_1'), { participants: ['alice', 'charlie'] }));
    await assertFails(updateDoc(doc(bobDb, 'calls', 'call_1'), { callerId: 'bob' }));
  });
});
