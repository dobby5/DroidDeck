/** A sort that keeps equal elements in their order, whatever the engine's own sort does. */
export function sortBy<T>(list: T[], compare: (a: T, b: T) => number): T[] {
  return list.map((value, index) => ({ value, index })).sort((a, b) => compare(a.value, b.value) || a.index - b.index).map((e) => e.value);
}

/** Lets other work run between slices of a long loop, so no single callback outlasts the engine's time budget. */
export function pause(): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, 0));
}
