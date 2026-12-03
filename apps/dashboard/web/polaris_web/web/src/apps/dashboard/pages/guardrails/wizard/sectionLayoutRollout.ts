import Store from '../../../store';

/** Accounts that see the toggle-card section layout in the create-policy wizard. */
const NEW_SECTION_LAYOUT_ACCOUNT_IDS = ['1726615470', '1000000'];

export function useNewSectionLayout(): boolean {
  const activeAccount = Store((state: { activeAccount?: string | number }) => state.activeAccount);
  return NEW_SECTION_LAYOUT_ACCOUNT_IDS.includes(String(activeAccount));
}
