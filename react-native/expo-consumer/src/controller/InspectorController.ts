import type { JsonObject } from '../sdk/TestDocuments';

export type SdkExchange = { request: unknown; result: unknown; at: number };
export type InspectorState = {
  /** What a command was refused for, or that it threw. Empty when the last one went through. */
  message: string;
  messageIsError: boolean;
  connectRequests: number;
  credentialRequests: number;
  lastCredentialRequest: string;
  lastConnect: SdkExchange | null;
  lastCall: SdkExchange | null;
  connectData: JsonObject | null;
  connecting: boolean;
  preparingCall: boolean;
};

export class InspectorController {
  private state: InspectorState = { message: '', messageIsError: false, connectRequests: 0, credentialRequests: 0,
    lastCredentialRequest: '', lastConnect: null, lastCall: null, connectData: null, connecting: false, preparingCall: false };
  private readonly listeners = new Set<() => void>();

  getSnapshot = (): InspectorState => this.state;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  update(change: Partial<InspectorState>): void {
    this.state = { ...this.state, ...change };
    this.listeners.forEach((listener) => listener());
  }
}
