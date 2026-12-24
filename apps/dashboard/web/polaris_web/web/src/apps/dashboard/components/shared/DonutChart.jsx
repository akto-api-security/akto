import React from 'react'
import HighchartsReact from "highcharts-react-official"
import Highcharts from "highcharts"
import { useRef } from "react";
import { useNavigate } from "react-router-dom"
import PersistStore from '../../../main/PersistStore';
import observeFunc from "../../pages/observe/transform"


// With `centered`, the title (and the line under it, if any) sit as one block on the middle of the ring.
const CAP_HEIGHT = 0.72
const SUBTITLE_SIZE = 12
const LINE_GAP = 8

function DonutChart({data, title, size,type,navUrl, isRequest, pieInnerSize, subtitle, navUrlBuilder, invertTextSizes, onSegmentClick, titleColor, titleFontWeight, sliceBorderWidth, centered, titleFontSize, exportingDisabled}) {
    const chartComponentRef = useRef(null)
    const navigate = useNavigate()
    const filtersMap = PersistStore(state => state.filtersMap)
    const setFiltersMap = PersistStore(state => state.setFiltersMap)


    let seriesData = []
    if(data && Object.keys(data).length > 0){
        seriesData = Object.keys(data).map((ele)=>{
            return {...data[ele], y: data[ele].text, name: ele }
        })
    }

    const chartOptions = {
        ...(exportingDisabled ? { exporting: { enabled: false } } : {}),
        chart:{
            type: 'pie',
            height: size + 10,
            width: size,
            className: 'pie-chart',
            margin: '10',
            events: (subtitle || centered) ? {
                render: function() {
                    const chart = this;
                    const centerX = chart.plotLeft + (chart.plotWidth / 2);
                    const centerY = chart.plotTop + (chart.plotHeight / 2);
                    
                    // Remove old labels if they exist
                    if (chart.titleLabel) {
                        chart.titleLabel.destroy();
                    }
                    if (chart.subtitleLabel) {
                        chart.subtitleLabel.destroy();
                    }
                    
                    let titleY = centerY - (invertTextSizes ? 10 : 5)
                    let subtitleY = centerY + 15
                    if (centered) {
                        const titleCap = (titleFontSize || 20) * CAP_HEIGHT
                        const subtitleCap = subtitle ? SUBTITLE_SIZE * CAP_HEIGHT : 0
                        const half = (titleCap + (subtitle ? LINE_GAP : 0) + subtitleCap) / 2
                        titleY = centerY - half + titleCap
                        subtitleY = centerY + half
                    }

                    // Add title
                    chart.titleLabel = chart.renderer.text(
                        title,
                        centerX,
                        titleY
                    )
                    .css({
                        fontSize: titleFontSize ? titleFontSize + 'px' : (invertTextSizes ? '12px' : '20px'),
                        fontWeight: titleFontWeight || (invertTextSizes ? 'normal' : '400'),
                        color: titleColor || (invertTextSizes ? '#666' : undefined),
                        textAlign: 'center'
                    })
                    .attr({
                        'text-anchor': 'middle'
                    })
                    .add();
                    
                    // Add subtitle
                    if (!subtitle) return
                    chart.subtitleLabel = chart.renderer.text(
                        subtitle,
                        centerX,
                        subtitleY
                    )
                    .css({
                        fontSize: invertTextSizes ? '20px' : '12px',
                        fontWeight: invertTextSizes ? '400' : 'normal',
                        color: invertTextSizes ? undefined : '#666',
                        textAlign: 'center'
                    })
                    .attr({
                        'text-anchor': 'middle'
                    })
                    .add();
                }
            } : undefined
        },
        credits:{
            enabled: false,
        },
        // Callers render their own legend; Highcharts' default one throws the pie off-center.
        legend: {
            enabled: false,
        },
        title: (subtitle || centered) ? { text: null } : {
            text: title,
            y: size*0.4,
        },
        tooltip: {
            backgroundColor: {
                linearGradient: [0, 0, 0, 60],
                stops: [
                    [0, '#FFFFFF'],
                    [1, '#E0E0E0']
                ]
            },
            headerFormat: '',
            formatter: function() {
                return `<b>${this.point.name} </b> ${observeFunc.formatNumberWithCommas(this.point.y)}`;
            },
            borderWidth: 1,
            borderColor: '#AAA'
        },
        plotOptions: {
            pie: {
              size: (size+'px'),
              innerSize: pieInnerSize ? pieInnerSize : '60%',
              ...(sliceBorderWidth !== undefined && { borderWidth: sliceBorderWidth }),
              dataLabels: {
                enabled: false
              },
              cursor: onSegmentClick || navUrlBuilder || navUrl ? 'pointer' : undefined
            },
            series: {
                point: {
                    events: {

                        click: (event) => {
                            const { point } = event;
                            if (onSegmentClick) {
                                onSegmentClick(point.filterValue || point.name);
                                return;
                            }
                            if (navUrlBuilder) {
                                const builtUrl = navUrlBuilder(navUrl, point.filterValue)
                                if (builtUrl) {
                                    window.open(builtUrl, '_blank', 'noopener,noreferrer')
                                }
                            }
                            else if(navUrl && navUrl ==='/dashboard/observe/sensitive/'){
                                if(isRequest){
                                    const filterUrl = `${navUrl}${point.name}`
                                    let updatedFiltersMap = { ...filtersMap };
                                    updatedFiltersMap[filterUrl] = {}
                                    const filterObj = [{key: "isRequest", label: "In request", value: [true]}]
                                    updatedFiltersMap[filterUrl]['filters'] = filterObj;
                                    updatedFiltersMap[filterUrl]['sort'] = [];
                                    setFiltersMap(updatedFiltersMap)
                                }
                                navigate(`${navUrl}${point.name}`);
                            }
                            else if( navUrl && navUrl ==='/dashboard/issues'){
                                const filterUrl = '/dashboard/issues/#open'
                                const filterUrl1 = '/dashboard/issues//#open'
                                let updatedFiltersMap = { ...filtersMap };
                                updatedFiltersMap[filterUrl] = {}
                                updatedFiltersMap[filterUrl1] = {}
                                let key = "issueCategory"
                                if(point.filterKey.toUpperCase() === "CRITICAL")
                                  key = "severity"
                                else if(point.filterKey.toUpperCase() === "HIGH")
                                  key = "severity"
                                else if(point.filterKey.toUpperCase() === "MEDIUM")
                                  key = "severity"
                                else if(point.filterKey.toUpperCase() === "LOW")
                                  key = "severity"
                                const filterObj = [{
                                    key: key,
                                    label: point.filterKey,
                                    value: [key === 'severity' ? point.filterKey.toUpperCase() : point.filterKey]
                                }
                               ]

                                updatedFiltersMap[filterUrl]['filters'] = filterObj;
                                updatedFiltersMap[filterUrl]['sort'] = [];
                                updatedFiltersMap[filterUrl1]['filters'] = filterObj;
                                updatedFiltersMap[filterUrl1]['sort'] = [];
                                setFiltersMap(updatedFiltersMap)
                                navigate(`${navUrl}`);
                            }
                        }
                    }
                }

            }
        },
        series:[{
            data: seriesData,
            colorByPoint: true,
            states: {
                inactive: {
                    opacity: 1
                }
            }
        }]
    }

    return (
        <HighchartsReact 
            highcharts={Highcharts} 
            options={chartOptions} 
            ref={chartComponentRef}
        />
    )
}

export default DonutChart