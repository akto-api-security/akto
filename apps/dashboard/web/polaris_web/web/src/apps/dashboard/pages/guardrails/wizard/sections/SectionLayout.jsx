import SectionHeader from '../components/SectionHeader';

export default function SectionLayout({ kicker, title, description, stepNumber, owaspThreats, children }) {
    return (<div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader kicker={kicker} title={title} description={description} stepNumber={stepNumber} owaspThreats={owaspThreats}/>
      {children}
    </div>);
}
