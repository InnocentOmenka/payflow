
interface SummaryCardProps {
  title: string
  value: string
  change: string
}

function SummaryCard({ title, value, change }: SummaryCardProps) {
  return (
    <div className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm">
      <p className="text-sm text-slate-500">{title}</p>

      <h3 className="mt-3 text-2xl font-bold text-slate-900">
        {value}
      </h3>

      <p className="mt-2 text-xs font-medium text-green-600">
        {change}
      </p>
    </div>
  )
}

export default SummaryCard
