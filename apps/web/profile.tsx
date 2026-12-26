import type { Account } from "../../core/media.ts";

export function Profile({ user }: { user: Account }) {
  return (
    <main className="profile-tools">
      <section className="profile-identity">
        <small>Signed in as {user.username}</small>
        <h1>{user.profileName ?? user.username}</h1>
        <p>Open Devices to pair your Android app or manage signed-in devices.</p>
      </section>
    </main>
  );
}
