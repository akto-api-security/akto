// Shown at once on click, while the Rewind's code downloads; on a slow or busy dashboard that can take a moment.
// Inline styles: the overlay's stylesheet arrives with that same download.
const RewindLoading = () => (
    <div role="status" style={{ position: 'fixed', inset: 0, zIndex: 10000, background: '#08041A', display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#E4DBFF', fontSize: 28, fontWeight: 700 }}>
        Rewinding your year…
    </div>
);

export default RewindLoading;
