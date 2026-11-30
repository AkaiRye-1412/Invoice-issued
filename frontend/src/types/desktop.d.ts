export {}

declare global {
  interface Window {
    /** Electron preload 注入的三个桥接 API（04 §2.5）；浏览器直开时为 undefined。 */
    desktop?: {
      pickFolder(): Promise<string | null>
      getAppToken(): Promise<string>
      onGrabState(cb: (state: string) => void): () => void
    }
  }
}
