let stylesPromise: Promise<void> | undefined;

export function loadCuteUiStyles(): Promise<void> {
  stylesPromise ??= Promise.all([
    import('./cuteui.css'),
    import('./legacy/theme.css'),
    import('./legacy/components.css'),
    import('./legacy/map/map.css'),
  ]).then(
    () => undefined,
    (error: unknown) => {
      stylesPromise = undefined;
      throw error;
    },
  );
  return stylesPromise;
}
