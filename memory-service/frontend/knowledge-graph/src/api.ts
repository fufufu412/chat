// API Service for connecting to memory-service backend

const API_BASE = 'http://192.168.126.128:8080/api/v1';

export interface PersonNode {
  id: string;
  label: string;
  type: 'person' | 'memory' | 'entity' | 'event';
  x: number;
  y: number;
  data: Record<string, string>;
}

export interface RelationshipEdge {
  id: string;
  source: string;
  target: string;
  label: string;
  type: string;
}

export interface GraphData {
  nodes: PersonNode[];
  edges: RelationshipEdge[];
}

export async function fetchPersonGraph(personId: string): Promise<GraphData> {
  const response = await fetch(`${API_BASE}/memory/graph/${personId}`);
  if (!response.ok) {
    throw new Error(`Failed to fetch graph: ${response.statusText}`);
  }
  return response.json();
}

export async function searchPersons(query: string): Promise<PersonNode[]> {
  const response = await fetch(`${API_BASE}/memory/search?q=${encodeURIComponent(query)}`);
  if (!response.ok) {
    throw new Error(`Failed to search: ${response.statusText}`);
  }
  return response.json();
}

export async function getPersonDetails(personId: string): Promise<PersonNode> {
  const response = await fetch(`${API_BASE}/memory/${personId}`);
  if (!response.ok) {
    throw new Error(`Failed to get details: ${response.statusText}`);
  }
  return response.json();
}
