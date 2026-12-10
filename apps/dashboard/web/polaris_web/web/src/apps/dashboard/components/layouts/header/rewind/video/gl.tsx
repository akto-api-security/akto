import React, {useLayoutEffect, useRef} from 'react';
import {
	ACESFilmicToneMapping,
	AmbientLight,
	Camera,
	Color,
	DirectionalLight,
	DoubleSide,
	ExtrudeGeometry,
	LinearSRGBColorSpace,
	Mesh,
	MeshPhysicalMaterial,
	NoToneMapping,
	PerspectiveCamera,
	PlaneGeometry,
	PMREMGenerator,
	Scene,
	ShaderMaterial,
	Vector2,
	WebGLRenderer,
} from 'three';
import {SVGLoader} from 'three/examples/jsm/loaders/SVGLoader.js';
import {RoomEnvironment} from 'three/examples/jsm/environments/RoomEnvironment.js';
import {AbsoluteFill, getRemotionEnvironment, useCurrentFrame, useVideoConfig} from 'remotion';

// Plain three.js (no react-three-fiber): each layer owns one canvas and renders synchronously
// on every frame, so it works the same in the Remotion renderer and in the in-app Player.

const MARK =
	'M21.6259 0C21.3917 0 21.1107 0.09375 20.8297 0.1875L1.34719 9.1875C-0.900797 10.2188 -0.151469 13.5469 2.23701 13.5469H10.4796V21.7969C10.4796 23.2031 11.6504 24 12.7744 24C13.5706 24 14.4136 23.625 14.8351 22.6875L23.827 3.1875C24.4827 1.64062 23.1714 0 21.6259 0Z';

const canvasStyle: React.CSSProperties = {position: 'absolute', inset: 0, width: '100%', height: '100%'};

const makeRenderer = (canvas: HTMLCanvasElement, width: number, height: number, alpha: boolean, antialias: boolean) => {
	// the video renderer screenshots the canvas, so it must keep the buffer; the live player need not
	const r = new WebGLRenderer({canvas, alpha, antialias, preserveDrawingBuffer: getRemotionEnvironment().isRendering});
	r.setPixelRatio(1);
	r.setSize(width, height, false);
	return r;
};
const release = (r: WebGLRenderer) => {
	r.dispose();
	r.forceContextLoss();
};

// ------------------------------------------------------------------ gradient field
const FRAG = /* glsl */ `
uniform float uTime; uniform vec3 c1; uniform vec3 c2; uniform vec3 c3; uniform vec3 c4; uniform vec2 uRes; uniform float uGrain;
varying vec2 vUv;
float hash(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453);}
float noise(vec2 p){vec2 i=floor(p),f=fract(p);vec2 u=f*f*(3.-2.*f);
  return mix(mix(hash(i),hash(i+vec2(1,0)),u.x),mix(hash(i+vec2(0,1)),hash(i+vec2(1,1)),u.x),u.y);}
float fbm(vec2 p){float v=0.,a=.5;for(int i=0;i<3;i++){v+=a*noise(p);p*=2.03;a*=.5;}return v;}
void main(){
  vec2 p=vUv*vec2(uRes.x/uRes.y,1.)*1.1;
  float t=uTime*.16;
  vec2 q=vec2(fbm(p+vec2(0.,t)),fbm(p+vec2(5.2,1.3)-t));
  vec2 r=vec2(fbm(p+3.*q+vec2(1.7,9.2)+t*1.4),fbm(p+3.*q+vec2(8.3,2.8)-t*.9));
  float n=fbm(p+2.6*r);
  vec3 col=mix(c1,c2,smoothstep(.36,.56,n));
  col=mix(col,c3,smoothstep(.62,.74,length(q)*.95));
  col=mix(col,c4,smoothstep(.6,.7,r.x)*.95);
  float g=hash(floor(vUv*uRes)+floor(uTime*24.)*17.)-.5;
  col+=g*uGrain;
  gl_FragColor=vec4(col,1.);
}`;
const VERT = /* glsl */ `varying vec2 vUv; void main(){vUv=uv; gl_Position=vec4(position.xy,0.,1.);}`;

/** A slow, living gradient made of warped noise, with film grain. Colours are sRGB hex. */
export const GradientField: React.FC<{colors: [string, string, string, string]; speed?: number; grain?: number}> = ({colors, speed = 1, grain = 0.09}) => {
	const frame = useCurrentFrame();
	const {fps, width, height} = useVideoConfig();
	const canvas = useRef<HTMLCanvasElement>(null);
	const gl = useRef<{r: WebGLRenderer; scene: Scene; cam: Camera; mat: ShaderMaterial} | null>(null);
	useLayoutEffect(() => {
		const r = makeRenderer(canvas.current!, width, height, false, false);
		r.outputColorSpace = LinearSRGBColorSpace; // hex values go straight to the screen
		r.toneMapping = NoToneMapping;
		const mat = new ShaderMaterial({
			vertexShader: VERT,
			fragmentShader: FRAG,
			uniforms: {uTime: {value: 0}, c1: {value: new Color()}, c2: {value: new Color()}, c3: {value: new Color()}, c4: {value: new Color()}, uRes: {value: new Vector2(width, height)}, uGrain: {value: 0}},
			depthTest: false,
		});
		const geo = new PlaneGeometry(2, 2);
		const scene = new Scene();
		const mesh = new Mesh(geo, mat);
		mesh.frustumCulled = false;
		scene.add(mesh);
		gl.current = {r, scene, cam: new Camera(), mat};
		return () => {
			geo.dispose();
			mat.dispose();
			release(r);
			gl.current = null;
		};
	}, [width, height]);
	useLayoutEffect(() => {
		const g = gl.current;
		if (!g) return;
		g.mat.uniforms.uTime.value = (frame / fps) * speed;
		g.mat.uniforms.uGrain.value = grain;
		(['c1', 'c2', 'c3', 'c4'] as const).forEach((k, i) => (g.mat.uniforms[k].value as Color).setHex(parseInt(colors[i].slice(1), 16), LinearSRGBColorSpace));
		g.r.render(g.scene, g.cam);
	});
	return (
		<AbsoluteFill>
			<canvas ref={canvas} width={width} height={height} style={canvasStyle} />
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ glossy 3D arrows
// Built once and never drawn: each layer draws its own clone and disposes it on unmount.
// (A renderer that draws a geometry adds a dispose listener to it, so one shared geometry
// would keep every past renderer, and its canvas, alive.)
let arrowGeometry: ExtrudeGeometry | null = null;
const getArrowGeometry = () => {
	if (arrowGeometry) return arrowGeometry;
	const data = new SVGLoader().parse(`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="${MARK}"/></svg>`);
	const g = new ExtrudeGeometry(SVGLoader.createShapes(data.paths[0]), {depth: 1.6, bevelEnabled: true, bevelThickness: 1.1, bevelSize: 0.9, bevelSegments: 12, curveSegments: 32});
	g.center();
	g.rotateX(Math.PI); // SVG y points down
	g.computeVertexNormals();
	arrowGeometry = g;
	return g;
};

export type ArrowPose = {x?: number; y?: number; z?: number; rx?: number; ry?: number; rz?: number; s?: number; color: string};

/** Transparent 3D layer with glossy Akto arrows. Units: an arrow is ~24 wide; the camera sits at z = 100. */
export const Arrows3D: React.FC<{arrows: ArrowPose[]}> = ({arrows}) => {
	const {width, height} = useVideoConfig();
	const canvas = useRef<HTMLCanvasElement>(null);
	const gl = useRef<{r: WebGLRenderer; scene: Scene; cam: PerspectiveCamera; geo: ExtrudeGeometry; meshes: Mesh<ExtrudeGeometry, MeshPhysicalMaterial>[]} | null>(null);
	useLayoutEffect(() => {
		const r = makeRenderer(canvas.current!, width, height, true, true);
		r.toneMapping = ACESFilmicToneMapping;
		r.toneMappingExposure = 0.9;
		const scene = new Scene();
		const pm = new PMREMGenerator(r);
		const env = pm.fromScene(new RoomEnvironment(), 0.03).texture;
		scene.environment = env;
		scene.environmentIntensity = 0.45;
		scene.add(new AmbientLight(0xffffff, 0.15));
		const key = new DirectionalLight(0xffffff, 1.1);
		key.position.set(40, 60, 80);
		const fill = new DirectionalLight(0xffb3d9, 0.5);
		fill.position.set(-60, -20, 40);
		scene.add(key, fill);
		const cam = new PerspectiveCamera(30, width / height, 0.5, 2000);
		cam.position.set(0, 0, 100);
		const geo = getArrowGeometry().clone();
		gl.current = {r, scene, cam, geo, meshes: []};
		return () => {
			gl.current?.meshes.forEach((m) => m.material.dispose());
			geo.dispose();
			env.dispose();
			pm.dispose();
			release(r);
			gl.current = null;
		};
	}, [width, height]);
	useLayoutEffect(() => {
		const g = gl.current;
		if (!g) return;
		while (g.meshes.length < arrows.length) {
			const m = new Mesh(g.geo, new MeshPhysicalMaterial({roughness: 0.38, metalness: 0, clearcoat: 1, clearcoatRoughness: 0.08, side: DoubleSide}));
			g.meshes.push(m);
			g.scene.add(m);
		}
		g.meshes.forEach((m, i) => {
			const a = arrows[i];
			m.visible = !!a;
			if (!a) return;
			m.position.set(a.x ?? 0, a.y ?? 0, a.z ?? 0);
			m.rotation.set(a.rx ?? 0, a.ry ?? 0, a.rz ?? 0);
			m.scale.setScalar(a.s ?? 1);
			m.material.color.set(a.color);
		});
		g.r.render(g.scene, g.cam);
	});
	return (
		<AbsoluteFill>
			<canvas ref={canvas} width={width} height={height} style={canvasStyle} />
		</AbsoluteFill>
	);
};
