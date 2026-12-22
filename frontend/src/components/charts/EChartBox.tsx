import { useEffect, useRef } from 'react'
import * as echarts from 'echarts'
import type { EChartsOption } from 'echarts'
import { useTheme } from '@/lib/theme'

interface EChartBoxProps {
  option: EChartsOption
  height?: number
  ariaLabel: string
  className?: string
}

export function EChartBox({ option, height = 260, ariaLabel, className }: EChartBoxProps) {
  const containerRef = useRef<HTMLDivElement>(null)
  const chartRef = useRef<echarts.ECharts | null>(null)
  const { resolved } = useTheme()

  useEffect(() => {
    const el = containerRef.current
    if (!el) return

    const chart = echarts.init(el, resolved === 'dark' ? 'dark' : undefined, {
      renderer: 'canvas',
    })
    chartRef.current = chart

    const ro = new ResizeObserver(() => {
      chart.resize()
    })
    ro.observe(el)

    return () => {
      ro.disconnect()
      chart.dispose()
      chartRef.current = null
    }
  }, [resolved])

  useEffect(() => {
    const chart = chartRef.current
    if (!chart) return
    chart.setOption(
      {
        backgroundColor: 'transparent',
        ...option,
      },
      { notMerge: false, lazyUpdate: true },
    )
  }, [option, resolved])

  return (
    <div
      ref={containerRef}
      role="img"
      aria-label={ariaLabel}
      style={{ height }}
      className={className ?? 'w-full'}
    />
  )
}
