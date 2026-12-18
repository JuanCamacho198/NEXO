/**
 * Where a password reset asked from this window stands. The link in the email
 * comes back through the loopback server, outside any component, so the stage
 * lives here for the welcome card to follow.
 */
export type PasswordRecoveryStage = 'idle' | 'waiting' | 'choosePassword' | 'linkFailed';

let stage = $state<PasswordRecoveryStage>('idle');
let email = $state('');

export const passwordRecovery = {
  get stage(): PasswordRecoveryStage {
    return stage;
  },
  get email(): string {
    return email;
  },
  waitForLink(address: string): void {
    email = address;
    stage = 'waiting';
  },
  choosePassword(address: string): void {
    email = address;
    stage = 'choosePassword';
  },
  linkFailed(): void {
    stage = 'linkFailed';
  },
  clear(): void {
    email = '';
    stage = 'idle';
  },
};
