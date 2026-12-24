let stylesPromise: Promise<void> | undefined;

export function loadCuteUiStyles(): Promise<void> {
  stylesPromise ??= import('./cuteui.css').then(
    () => undefined,
    (error: unknown) => {
      stylesPromise = undefined;
      throw error;
    },
  );
  return stylesPromise;
}
