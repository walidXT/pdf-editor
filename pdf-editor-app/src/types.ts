export type RGB = [number, number, number]; // 0..1
export type Family = 'sans' | 'serif' | 'mono';
interface Base { id: string; page: number }
/** text: an edited original text run (orig) or newly added text. x,y = baseline-left in PDF user space */
export interface TextObj extends Base { kind: 'text'; text: string; x: number; y: number; size: number; color: RGB; family: Family; bold: boolean; ang: number; w: number; cover?: { x: number; y: number; w: number; size: number }; bg?: RGB; orig?: boolean }
/** rect / ellipse / highlight (mul) / eraser cover (cover): two opposite corners in PDF user space */
export interface RectObj extends Base { kind: 'rect' | 'ell'; x1: number; y1: number; x2: number; y2: number; fill: RGB | null; stroke: RGB | null; sw: number; mul?: boolean; cover?: boolean }
export interface LineObj extends Base { kind: 'line'; x1: number; y1: number; x2: number; y2: number; color: RGB; sw: number; arrow: boolean }
export interface InkObj extends Base { kind: 'ink'; pts: number[]; color: RGB; sw: number }
/** image: x,y = bottom-left of the *displayed* box in PDF space, w,h displayed size, rot = page rotation (deg) */
export interface ImgObj extends Base { kind: 'img'; x: number; y: number; w: number; h: number; rot: number; img: string }
export type Obj = TextObj | RectObj | LineObj | InkObj | ImgObj;
export interface ImgData { bytes: Uint8Array; mime: 'image/png' | 'image/jpeg'; url: string; ratio: number }
