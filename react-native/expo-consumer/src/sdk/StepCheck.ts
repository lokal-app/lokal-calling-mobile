import type { CallStep, StepAnswer } from '@lokal-dev/react-native-calling';

import type { DemoSettings } from '../data/DemoSettings.ts';

export type StepControls = Pick<DemoSettings, 'stepReply' | 'stepDelaySeconds'>;

/**
 * The demo backend's answer to a call step, as the test switches say. An accept waits the chosen delay, then says go
 * or stop, or throws; "never" doesn't answer, so the SDK's timeout fails the call. NOT_CONNECTED is only noted: go.
 */
export async function answerStep(step: CallStep, controls: StepControls,
  wait: (millis: number) => Promise<void> = (millis) => new Promise((resolve) => setTimeout(resolve, millis))): Promise<StepAnswer> {
  if (step.kind === 'NOT_CONNECTED') return 'go';
  if (controls.stepReply === 'never') return new Promise<StepAnswer>(() => {});
  if (controls.stepDelaySeconds > 0) await wait(controls.stepDelaySeconds * 1000);
  if (controls.stepReply === 'throw') throw new Error('The backend failed to check the accept (test switch).');
  return controls.stepReply;
}
