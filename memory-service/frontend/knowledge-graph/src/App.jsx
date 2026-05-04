import React, { useEffect, useRef, useState } from 'react';
import * as d3 from 'd3';
import './App.css';

const API_BASE = 'http://localhost:8080/api/v1';

// Morandi Color Palette - Enhanced
const COLORS = {
  person: '#9CAF88',
  event: '#D4C8B0',
  activity: '#C8A8A0',
  personality: '#A8A8C0',
  hobby: '#E0C0B0',
  emotion: '#A09080',
  location: '#88B0A0',
  item: '#B0A088',
  dislike: '#C9A9A6',
  memory: '#A8B5A0',
  entity: '#8EAFC2',
  unknown: '#A0A0A0',
};

// Pixel border colors
const PIXEL_BORDER = '#4A4A4A';
const PIXEL_SHADOW = 'rgba(74, 74, 74, 0.35)';

const TYPE_LABELS = {
  person: '人物',
  event: '事件',
  activity: '活动',
  personality: '性格',
  hobby: '爱好',
  emotion: '情感',
  location: '地点',
  item: '物品',
  dislike: '不喜欢',
  memory: '记忆',
  entity: '实体',
  unknown: '未知',
};

function App() {
  const svgRef = useRef(null);
  const containerRef = useRef(null);
  const simulationRef = useRef(null);
  const [hoveredNode, setHoveredNode] = useState(null);
  const [clickedEdge, setClickedEdge] = useState(null);
  const [graphData, setGraphData] = useState({ nodes: [], edges: [] });
  const [loading, setLoading] = useState(true);
  const [users, setUsers] = useState([]);
  const [selectedUser, setSelectedUser] = useState(null);
  const [sidebarOpen, setSidebarOpen] = useState(true);

  // Fetch all users on mount
  useEffect(() => {
    fetch(`${API_BASE}/memory/users`)
      .then(res => res.json())
      .then(data => {
        if (data.success && data.users) {
          setUsers(data.users);
          if (data.users.length > 0) {
            setSelectedUser(data.users[0].user_id);
          }
        }
        setLoading(false);
      })
      .catch(err => {
        console.error('Failed to fetch users:', err);
        setLoading(false);
      });
  }, []);

  // Fetch graph data when user changes
  useEffect(() => {
    if (!selectedUser) return;

    fetch(`${API_BASE}/memory/graph/${selectedUser}`)
      .then(res => res.json())
      .then(data => {
        if (data.success) {
          const nodes = data.nodes.map(n => ({
            id: n.id,
            name: n.label,
            type: n.type === 'memory' ? 'memory' : (n.type === 'person' ? 'person' : 'entity'),
            description: n.data?.text || n.data?.name || '',
          }));
          const edges = data.edges.map(e => ({
            source: e.source,
            target: e.target,
            label: e.label,
            source_name: nodes.find(n => n.id === e.source)?.name || '',
            target_name: nodes.find(n => n.id === e.target)?.name || '',
          }));
          setGraphData({ nodes, edges });
        }
      })
      .catch(err => {
        console.error('Failed to fetch graph:', err);
      });
  }, [selectedUser]);

  // Draw graph with D3
  useEffect(() => {
    if (!graphData.nodes.length) return;
    drawGraph();
    return () => {
      if (simulationRef.current) {
        simulationRef.current.stop();
      }
    };
  }, [graphData]);

  const drawGraph = () => {
    const container = containerRef.current;
    if (!container) return;

    const width = container.clientWidth;
    const height = container.clientHeight;

    d3.select(svgRef.current).selectAll('*').remove();

    const svg = d3.select(svgRef.current)
      .attr('width', width)
      .attr('height', height);

    const g = svg.append('g');

    const zoom = d3.zoom()
      .scaleExtent([0.2, 4])
      .on('zoom', (event) => {
        g.attr('transform', event.transform);
      });

    svg.call(zoom);

    svg.on('click', function(event) {
      if (event.target.tagName === 'svg') {
        setClickedEdge(null);
      }
    });

    const { nodes, edges } = graphData;

    if (!nodes.length) {
      // Empty state with pixel art style
      const emptyGroup = g.append('g').attr('transform', `translate(${width / 2}, ${height / 2})`);

      emptyGroup.append('rect')
        .attr('x', -80)
        .attr('y', -40)
        .attr('width', 160)
        .attr('height', 80)
        .attr('fill', '#FFFFFF')
        .attr('stroke', PIXEL_BORDER)
        .attr('stroke-width', 3);

      emptyGroup.append('text')
        .attr('x', 0)
        .attr('y', -5)
        .attr('text-anchor', 'middle')
        .attr('fill', '#9C8B7A')
        .attr('font-family', 'var(--font-pixel)')
        .attr('font-size', '10px')
        .text('暂无图数据');

      emptyGroup.append('text')
        .attr('x', 0)
        .attr('y', 15)
        .attr('text-anchor', 'middle')
        .attr('fill', '#B5B8C8')
        .attr('font-family', 'var(--font-pixel)')
        .attr('font-size', '7px')
        .text('选择左侧人物查看');
      return;
    }

    const nodeMap = new Map(nodes.map(n => [n.id, n]));
    const validEdges = edges.filter(e =>
      nodeMap.has(e.source) && nodeMap.has(e.target)
    );

    const centerX = width / 2;
    const centerY = height / 2;

    const simulation = d3.forceSimulation(nodes)
      .force('link', d3.forceLink(validEdges)
        .id(d => d.id)
        .distance(150)
        .strength(0.4))
      .force('charge', d3.forceManyBody().strength(-400))
      .force('center', d3.forceCenter(centerX, centerY))
      .force('collision', d3.forceCollide().radius(55))
      .force('x', d3.forceX(centerX).strength(0.04))
      .force('y', d3.forceY(centerY).strength(0.04));

    simulationRef.current = simulation;

    // Pixel-style dashed edges
    const link = g.append('g')
      .selectAll('path')
      .data(validEdges)
      .join('path')
      .attr('fill', 'none')
      .attr('stroke', '#9C8B7A')
      .attr('stroke-opacity', 0.6)
      .attr('stroke-width', 3)
      .attr('stroke-dasharray', '8,4')
      .attr('cursor', 'pointer');

    // Edge shadow effect
    const linkShadow = g.append('g')
      .selectAll('path')
      .data(validEdges)
      .join('path')
      .attr('fill', 'none')
      .attr('stroke', 'rgba(74, 74, 74, 0.15)')
      .attr('stroke-width', 8)
      .attr('cursor', 'pointer');

    // Invisible hit area for edge interaction
    const linkHitArea = g.append('g')
      .selectAll('path')
      .data(validEdges)
      .join('path')
      .attr('fill', 'none')
      .attr('stroke', 'transparent')
      .attr('stroke-width', 20)
      .attr('cursor', 'pointer');

    const node = g.append('g')
      .selectAll('g')
      .data(nodes)
      .join('g')
      .attr('cursor', 'pointer')
      .call(d3.drag()
        .on('start', dragstarted)
        .on('drag', dragged)
        .on('end', dragended));

    // Node shadow (pixel style offset)
    node.append('rect')
      .attr('class', 'node-shadow')
      .attr('x', d => d.type === 'person' ? -34 : -26)
      .attr('y', d => d.type === 'person' ? -34 : -26)
      .attr('width', d => d.type === 'person' ? 72 : 56)
      .attr('height', d => d.type === 'person' ? 72 : 56)
      .attr('fill', PIXEL_SHADOW);

    // Node main body (square for pixel art)
    node.append('rect')
      .attr('class', 'node-body')
      .attr('x', d => d.type === 'person' ? -36 : -28)
      .attr('y', d => d.type === 'person' ? -36 : -28)
      .attr('width', d => d.type === 'person' ? 72 : 56)
      .attr('height', d => d.type === 'person' ? 72 : 56)
      .attr('fill', d => COLORS[d.type] || COLORS.unknown)
      .attr('stroke', PIXEL_BORDER)
      .attr('stroke-width', 3);

    // Pixel corner decorations (white squares for pixel effect)
    node.append('rect')
      .attr('x', d => d.type === 'person' ? -36 : -28)
      .attr('y', d => d.type === 'person' ? -36 : -28)
      .attr('width', 6)
      .attr('height', 6)
      .attr('fill', '#FFFFFF')
      .attr('opacity', 0.4);

    node.append('rect')
      .attr('x', d => d.type === 'person' ? 30 : 22)
      .attr('y', d => d.type === 'person' ? 30 : 22)
      .attr('width', 6)
      .attr('height', 6)
      .attr('fill', '#FFFFFF')
      .attr('opacity', 0.4);

    // Node label
    node.append('text')
      .attr('x', 0)
      .attr('y', 4)
      .attr('text-anchor', 'middle')
      .attr('fill', '#FFFFFF')
      .attr('font-family', 'var(--font-sans)')
      .attr('font-size', d => d.type === 'person' ? '12px' : '10px')
      .attr('font-weight', '600')
      .attr('pointer-events', 'none')
      .attr('style', 'text-shadow: 1px 1px 0 rgba(0,0,0,0.3)')
      .text(d => (d.name || '未命名').substring(0, d.type === 'person' ? 4 : 5));

    // Node hover effect - Smooth animation
    node.on('mouseenter', function(event, d) {
      d3.select(this).select('.node-body')
        .transition()
        .duration(200)
        .ease(d3.easeCubicOut)
        .attr('stroke-width', 4)
        .attr('filter', 'brightness(1.1)');

      d3.select(this).select('.node-shadow')
        .transition()
        .duration(200)
        .ease(d3.easeCubicOut)
        .attr('x', d.type === 'person' ? -30 : -22)
        .attr('y', d.type === 'person' ? -30 : -22);

      setHoveredNode(d);
    });

    node.on('mouseleave', function(event, d) {
      d3.select(this).select('.node-body')
        .transition()
        .duration(200)
        .ease(d3.easeCubicOut)
        .attr('stroke-width', 3)
        .attr('filter', 'brightness(1)');

      d3.select(this).select('.node-shadow')
        .transition()
        .duration(200)
        .ease(d3.easeCubicOut)
        .attr('x', d.type === 'person' ? -34 : -26)
        .attr('y', d.type === 'person' ? -34 : -26);

      setHoveredNode(null);
    });

    node.on('click', function(event, d) {
      event.stopPropagation();
      setHoveredNode(d);
    });

    // Edge interactions - Smooth animation
    linkHitArea.on('mouseenter', function(event, d) {
      link.transition()
        .duration(200)
        .ease(d3.easeCubicOut)
        .attr('stroke-opacity', 0.9)
        .attr('stroke-width', 4);
      setClickedEdge(d);
    });

    linkHitArea.on('mouseleave', function() {
      link.transition()
        .duration(200)
        .ease(d3.easeCubicOut)
        .attr('stroke-opacity', 0.6)
        .attr('stroke-width', 3);
      setClickedEdge(null);
    });

    linkHitArea.on('click', function(event, d) {
      event.stopPropagation();
      setClickedEdge(d);
    });

    simulation.on('tick', () => {
      const curvedPath = d => {
        const dx = d.target.x - d.source.x;
        const dy = d.target.y - d.source.y;
        const dr = Math.sqrt(dx * dx + dy * dy) * 1.8;
        return `M${d.source.x},${d.source.y}A${dr},${dr} 0 0,1 ${d.target.x},${d.target.y}`;
      };

      link.attr('d', curvedPath);
      linkShadow.attr('d', curvedPath);
      linkHitArea.attr('d', curvedPath);

      node.attr('transform', d => `translate(${d.x},${d.y})`);
    });

    // Entrance animation - Smooth with bounce effect
    node.attr('opacity', 0)
      .transition()
      .duration(600)
      .delay((d, i) => i * 40)
      .ease(d3.easeCubicOut)
      .attr('opacity', 1);

    link.attr('opacity', 0)
      .transition()
      .duration(600)
      .delay((d, i) => i * 30 + 200)
      .ease(d3.easeCubicOut)
      .attr('opacity', 0.6);

    function dragstarted(event, d) {
      if (!event.active) simulation.alphaTarget(0.4).restart();
      d.fx = d.x;
      d.fy = d.y;
    }

    function dragged(event, d) {
      d.fx = event.x;
      d.fy = event.y;
    }

    function dragended(event, d) {
      if (!event.active) simulation.alphaTarget(0);
      d.fx = null;
      d.fy = null;
    }

    setTimeout(() => {
      svg.transition()
        .duration(800)
        .ease(d3.easeCubicOut)
        .call(zoom.transform, d3.zoomIdentity.translate(0, 0).scale(1));
    }, 800);
  };

  if (loading) {
    return (
      <div className="loading-screen">
        <div className="loading-spinner" />
        <p className="loading-text">加载中...</p>
      </div>
    );
  }

  return (
    <div className="app">
      {/* Header */}
      <header className="header">
        <div className="header-title">知识图谱</div>
        <div className="header-info">
          {selectedUser && (
            <span className="current-user">
              当前: {selectedUser} ({graphData.nodes.length} 节点)
            </span>
          )}
        </div>
        <div className="header-actions">
          <button className="btn btn-secondary">智能提取</button>
          <button className="btn btn-primary">+ 添加人物</button>
        </div>
      </header>

      {/* Sidebar */}
      <aside className={`sidebar ${sidebarOpen ? 'open' : ''}`}>
        <div className="sidebar-header">
          <h2 className="sidebar-title">人物列表</h2>
          <button
            className="sidebar-toggle"
            onClick={() => setSidebarOpen(!sidebarOpen)}
          >
            {sidebarOpen ? '<' : '>'}
          </button>
        </div>
        {sidebarOpen && (
          <div className="sidebar-content">
            {users.length === 0 ? (
              <p className="sidebar-empty">暂无人物数据</p>
            ) : (
              <ul className="user-list">
                {users.map(user => (
                  <li
                    key={user.user_id}
                    className={`user-item ${selectedUser === user.user_id ? 'active' : ''}`}
                    onClick={() => setSelectedUser(user.user_id)}
                  >
                    <div className="user-info">
                      <span className="user-name">{user.user_id}</span>
                      <span className="user-stats">
                        {user.memory_count} 记忆 · {user.entity_count} 实体
                      </span>
                    </div>
                    {user.person_names && user.person_names.length > 0 && (
                      <div className="user-persons">
                        {user.person_names.slice(0, 3).map((name, idx) => (
                          <span key={idx} className="person-tag">{name}</span>
                        ))}
                      </div>
                    )}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
      </aside>

      {/* Main Content */}
      <div className="main-container">
        {/* Graph Area */}
        <div className="graph-wrapper">
          <div className="graph-container" ref={containerRef}>
            <svg ref={svgRef} />

            {hoveredNode && (
              <div className="hover-info">
                <div className="hover-type">{TYPE_LABELS[hoveredNode.type] || '未知'}</div>
                <div className="hover-name">{hoveredNode.name || '未命名'}</div>
                {hoveredNode.description && (
                  <div className="hover-desc">{hoveredNode.description}</div>
                )}
              </div>
            )}

            {clickedEdge && (
              <div className="edge-info">
                <div className="edge-names">
                  <span>{clickedEdge.source_name}</span>
                  <span className="edge-arrow">→</span>
                  <span>{clickedEdge.target_name}</span>
                </div>
                <div className="edge-label">{clickedEdge.label}</div>
              </div>
            )}

            <div className="graph-legend">
              {Object.entries({
                person: '人物',
                memory: '记忆',
                entity: '实体',
              }).map(([type, label]) => (
                <div key={type} className="legend-item">
                  <span className="legend-dot" style={{ background: COLORS[type] }} />
                  <span>{label}</span>
                </div>
              ))}
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}

export default App;
