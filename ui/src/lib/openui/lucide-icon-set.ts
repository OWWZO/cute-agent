import {
  Activity, Airplay, AlarmClock, Archive, ArrowDown, ArrowLeft, ArrowRight, ArrowUp,
  ArrowUpDown, ArrowUpRight, AtSign, Award, BadgeCheck, Ban, BarChart3, Battery,
  Bell, BellOff, Bookmark, BookOpen, Box, Briefcase, Bug, Building2, Calculator,
  Calendar, Camera, Car, Check, CheckCircle2, ChevronDown, ChevronLeft, ChevronRight,
  ChevronUp, ChevronsUpDown, Circle, CircleAlert, CircleCheck, CircleDollarSign,
  CircleDot, CircleHelp, CircleUser, CircleX, Clipboard, ClipboardCheck, ClipboardList,
  Clock, Cloud, CloudDownload, CloudUpload, Code2, Compass, Copy, CornerDownLeft, Cpu,
  CreditCard, Crown, Database, Download, Ellipsis, EllipsisVertical, ExternalLink, Eye,
  EyeOff, File, FileArchive, FileCheck, FileCode2, FileImage, FilePlus, FileSpreadsheet,
  FileText, Filter, Flag, Flame, Folder, FolderOpen, Gauge, Gift, GitBranch, Globe2,
  GraduationCap, Grid3X3, Hammer, HardDrive, Hash, Heart, History, Home, Image as ImageIcon,
  Inbox, Info, Key, Layers, LayoutDashboard, LayoutGrid, Library, Lightbulb, Link2,
  Link2Off, List, ListChecks, Loader2, Lock, LogOut, Mail, MapPin, Maximize2, Megaphone,
  Menu, MessageCircle, MessageSquare, Mic, Minus, Monitor, Moon, MousePointer2, Music,
  Newspaper, Package, PanelLeft, Pause, PenTool, Pencil, Phone, PieChart, Pin, Plane,
  Play, Plus, Puzzle, QrCode, Radio, RefreshCw, RotateCcw, Save, ScanSearch, Search, Send,
  Server, Settings, Share2, Shield, ShieldCheck, ShoppingBag, ShoppingCart,
  SlidersHorizontal, Smartphone, Sparkles, Square, SquarePen, Star, Sun, Table, Tag,
  Target, Terminal, Trash2, TrendingDown, TrendingUp, TriangleAlert, Trophy, Tv, Upload,
  User, UserCheck, UserPlus, Users, Video, Volume2, Wallet, WandSparkles, Wrench, X, Zap,
} from "lucide-react";
import type { ComponentType } from "react";

export type LucideIconLike = ComponentType<{
  size?: number | string;
  strokeWidth?: number | string;
  className?: string;
  "aria-hidden"?: boolean | "true" | "false";
}>;

/**
 * 常用图标的静态映射。OpenUI 卡片与 Glyph 共用一个表，避免两处各写一份。
 *
 * 不要改回 `lucide-react/dynamicIconImports`：那张表是 1700+ 个动态 import，
 * dev 下会被 Vite 展开成上千个碎 chunk（实测单页 3952 个模块请求、冷加载 5–54s）。
 * 未收录的图标由 OpenUI 自己的 category fallback（circle-dot）兜底。
 */
export const LUCIDE_ICONS: Record<string, LucideIconLike> = {
  activity: Activity, airplay: Airplay, "alarm-clock": AlarmClock, archive: Archive,
  "arrow-down": ArrowDown, "arrow-left": ArrowLeft, "arrow-right": ArrowRight, "arrow-up": ArrowUp,
  "arrow-up-down": ArrowUpDown, "arrow-up-right": ArrowUpRight, "at-sign": AtSign, award: Award,
  "badge-check": BadgeCheck, ban: Ban, "bar-chart-3": BarChart3, "bar-chart": BarChart3,
  battery: Battery, bell: Bell, "bell-off": BellOff, bookmark: Bookmark, "book-open": BookOpen,
  box: Box, briefcase: Briefcase, bug: Bug, "building-2": Building2, calculator: Calculator,
  calendar: Calendar, camera: Camera, car: Car, check: Check, "check-circle-2": CheckCircle2,
  "circle-check": CircleCheck, "chevron-down": ChevronDown, "chevron-left": ChevronLeft,
  "chevron-right": ChevronRight, "chevron-up": ChevronUp, "chevrons-up-down": ChevronsUpDown,
  circle: Circle, "circle-alert": CircleAlert, "circle-dollar-sign": CircleDollarSign,
  "circle-dot": CircleDot, "circle-help": CircleHelp, "circle-user": CircleUser,
  "circle-x": CircleX, clipboard: Clipboard, "clipboard-check": ClipboardCheck,
  "clipboard-list": ClipboardList, clock: Clock, cloud: Cloud, "cloud-download": CloudDownload,
  "cloud-upload": CloudUpload, code: Code2, "code-2": Code2, compass: Compass, copy: Copy,
  "corner-down-left": CornerDownLeft, cpu: Cpu, "credit-card": CreditCard, crown: Crown,
  database: Database, download: Download, ellipsis: Ellipsis, "more-horizontal": Ellipsis,
  "ellipsis-vertical": EllipsisVertical, "more-vertical": EllipsisVertical,
  "external-link": ExternalLink, eye: Eye, "eye-off": EyeOff, file: File,
  "file-archive": FileArchive, "file-check": FileCheck, "file-code": FileCode2,
  "file-code-2": FileCode2, "file-image": FileImage, "file-plus": FilePlus,
  "file-spreadsheet": FileSpreadsheet, "file-text": FileText, filter: Filter, flag: Flag,
  flame: Flame, folder: Folder, "folder-open": FolderOpen, gauge: Gauge, gift: Gift,
  "git-branch": GitBranch, globe: Globe2, "globe-2": Globe2, "graduation-cap": GraduationCap,
  "grid-3x3": Grid3X3, grid: Grid3X3, hammer: Hammer, "hard-drive": HardDrive, hash: Hash,
  heart: Heart, history: History, home: Home, image: ImageIcon, inbox: Inbox, info: Info,
  key: Key, layers: Layers, "layout-dashboard": LayoutDashboard, "layout-grid": LayoutGrid,
  library: Library, lightbulb: Lightbulb, link: Link2, "link-2": Link2, "link-2-off": Link2Off,
  list: List, "list-checks": ListChecks, "loader-2": Loader2, loader: Loader2, lock: Lock,
  "log-out": LogOut, mail: Mail, "map-pin": MapPin, "maximize-2": Maximize2, megaphone: Megaphone,
  menu: Menu, "message-circle": MessageCircle, "message-square": MessageSquare, mic: Mic,
  minus: Minus, monitor: Monitor, moon: Moon, "mouse-pointer-2": MousePointer2, music: Music,
  newspaper: Newspaper, package: Package, "panel-left": PanelLeft, pause: Pause,
  "pen-tool": PenTool, pencil: Pencil, phone: Phone, "pie-chart": PieChart, pin: Pin,
  plane: Plane, play: Play, plus: Plus, puzzle: Puzzle, "qr-code": QrCode, radio: Radio,
  "refresh-cw": RefreshCw, "rotate-ccw": RotateCcw, save: Save, "scan-search": ScanSearch,
  search: Search, send: Send, server: Server, settings: Settings, "share-2": Share2,
  share: Share2, shield: Shield, "shield-check": ShieldCheck, "shopping-bag": ShoppingBag,
  "shopping-cart": ShoppingCart, "sliders-horizontal": SlidersHorizontal, smartphone: Smartphone,
  sparkles: Sparkles, square: Square, "square-pen": SquarePen, star: Star, sun: Sun,
  table: Table, tag: Tag, target: Target, terminal: Terminal, "trash-2": Trash2, trash: Trash2,
  "trending-down": TrendingDown, "trending-up": TrendingUp, "triangle-alert": TriangleAlert,
  "alert-triangle": TriangleAlert, trophy: Trophy, tv: Tv, upload: Upload, user: User,
  "user-check": UserCheck, "user-plus": UserPlus, users: Users, video: Video, "volume-2": Volume2,
  wallet: Wallet, "wand-sparkles": WandSparkles, wand: WandSparkles, wrench: Wrench, x: X, zap: Zap,
};

const resolved = new Map<string, Promise<{ default: LucideIconLike }>>();

/**
 * `@openuidev/*` 的 IconWrapper 会 `import dynamicIconImports from "lucide-react/dynamicIconImports.mjs"`，
 * 再按名字取 `() => Promise<{ default: Icon }>`。vite.config.ts 把这个 specifier 指向本模块，
 * 于是在 dev 与 build 都只保留上面这一张静态表。
 */
export const LUCIDE_DYNAMIC_IMPORTS: Record<string, () => Promise<{ default: LucideIconLike }>> =
  Object.fromEntries(
    Object.entries(LUCIDE_ICONS).map(([name, Icon]) => [
      name,
      () => {
        let entry = resolved.get(name);
        if (!entry) {
          entry = Promise.resolve({ default: Icon });
          resolved.set(name, entry);
        }
        return entry;
      },
    ]),
  );

export default LUCIDE_DYNAMIC_IMPORTS;
