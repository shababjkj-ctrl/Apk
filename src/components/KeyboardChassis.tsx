import {
  CHASSIS_STYLES,
  KEYBOARD_ROWS,
  type ChassisTheme,
  type KeyDefinition,
  type LayerId,
  type LightingMode,
  type MacroDefinition,
} from '../data/keyboardData';

export type LayoutMorph = 'standard' | 'split' | 'compact' | 'apk';

interface KeyboardChassisProps {
  layer: LayerId;
  chassisTheme: ChassisTheme;
  lightingMode: LightingMode;
  layoutMorph: LayoutMorph;
  brightness: number;
  pressedCodes: Set<string>;
  rippleOrigin: { row: number; col: number; ts: number } | null;
  shiftActive: boolean;
  capsLock: boolean;
  keyHeatMap: Record<string, number>;
  macros: MacroDefinition[];
  onVirtualKeyPress: (key: KeyDefinition, rowIdx: number, colIdx: number) => void;
}

const SPLIT_LEFT_END_INDEX = [6, 6, 6, 6, 3];

// Dedicated 10-column mobile APK layout (zero horizontal overflow on 360px+ phones)
const APK_ROWS: string[][] = [
  ['d1', 'd2', 'd3', 'd4', 'd5', 'd6', 'd7', 'd8', 'd9', 'd0'],
  ['q', 'w', 'e', 'r', 't', 'y', 'u', 'i', 'o', 'p'],
  ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l'],
  ['lshift', 'z', 'x', 'c', 'v', 'b', 'n', 'm', 'backspace'],
  ['fn', 'comma', 'space', 'period', 'enter'],
];

const FLAT_KEY_MAP = new Map<string, KeyDefinition>(
  KEYBOARD_ROWS.flat().map((k) => [k.id, k])
);

export function KeyboardChassis({
  layer,
  chassisTheme,
  lightingMode,
  layoutMorph,
  brightness,
  pressedCodes,
  rippleOrigin,
  shiftActive,
  capsLock,
  keyHeatMap,
  macros,
  onVirtualKeyPress,
}: KeyboardChassisProps) {
  const theme = CHASSIS_STYLES[chassisTheme];
  const maxHeat = Math.max(1, ...Object.values(keyHeatMap));
  const glowOpacity = Math.max(0.1, brightness / 100);

  const getPrimaryLegend = (keyDef: KeyDefinition): string => {
    if (layer === 'macro' && keyDef.macroSlot) {
      const macro = macros.find((m) => m.slot === keyDef.macroSlot);
      return macro ? macro.shortcutLabel : `M${keyDef.macroSlot}`;
    }
    if (layer === 'bangla') {
      if (shiftActive && keyDef.banglaShiftLabel) return keyDef.banglaShiftLabel;
      return keyDef.banglaLabel ?? keyDef.label;
    }
    if (layer === 'dev') {
      return keyDef.devLabel ?? keyDef.label;
    }
    if (shiftActive && keyDef.shiftLabel) return keyDef.shiftLabel;
    if (keyDef.label.length === 1 && /[A-Z]/.test(keyDef.label)) {
      return shiftActive || capsLock ? keyDef.label : keyDef.label.toLowerCase();
    }
    return keyDef.label;
  };

  const getSecondaryLegend = (keyDef: KeyDefinition): string | null => {
    if (layer === 'macro' && keyDef.macroSlot) {
      const macro = macros.find((m) => m.slot === keyDef.macroSlot);
      return macro ? macro.name.split(' ')[0] : null;
    }
    if (layer === 'bangla' && keyDef.banglaShiftLabel) {
      return keyDef.banglaShiftLabel;
    }
    if (layer === 'bangla' && keyDef.label.length === 1) {
      return keyDef.label;
    }
    if (layer === 'dev' && keyDef.label.length === 1 && keyDef.devLabel !== keyDef.label) {
      return keyDef.label;
    }
    if (layer === 'qwerty' && keyDef.shiftLabel) {
      return keyDef.shiftLabel;
    }
    return null;
  };

  const getLightingRingStyle = (
    keyDef: KeyDefinition,
    rowIdx: number,
    colIdx: number,
    isPressed: boolean
  ): string | undefined => {
    if (lightingMode === 'stealth' && !isPressed) return undefined;

    if (isPressed) {
      return `0 0 ${Math.round(18 * glowOpacity)}px rgba(245, 158, 11, ${0.8 * glowOpacity})`;
    }

    if (lightingMode === 'heatmap') {
      const count = keyHeatMap[keyDef.code] ?? 0;
      if (count === 0) return undefined;
      const ratio = count / maxHeat;
      const r = Math.round(56 + ratio * 199);
      const g = Math.round(189 - ratio * 120);
      const b = Math.round(248 - ratio * 210);
      return `inset 0 0 12px rgba(${r}, ${g}, ${b}, ${0.55 * glowOpacity}), 0 0 8px rgba(${r}, ${g}, ${b}, ${0.35 * glowOpacity})`;
    }

    if (lightingMode === 'ripple' && rippleOrigin) {
      const dist = Math.hypot(rowIdx - rippleOrigin.row, colIdx - rippleOrigin.col);
      if (dist <= 2.6) {
        const strength = Math.max(0.15, 1 - dist / 3) * glowOpacity;
        return `0 0 12px rgba(56, 189, 248, ${strength})`;
      }
    }

    if (lightingMode === 'aurora') {
      const hue = (colIdx * 22 + rowIdx * 28) % 360;
      return `inset 0 -2px 0 hsla(${hue}, 85%, 60%, ${0.65 * glowOpacity})`;
    }

    return undefined;
  };

  const renderApkSoftDeck = (visibilityClass: string) => (
    <div
      className={`${visibilityClass} mx-auto w-full max-w-[440px] rounded-2xl border ${theme.caseBorder} ${theme.caseBg} p-2.5 shadow-[0_24px_60px_rgba(0,0,0,0.65)] select-none`}
    >
      <div className={`rounded-xl border border-black/50 ${theme.plateBg} p-2 space-y-1.5`}>
        {APK_ROWS.map((rowIds, rowIdx) => (
          <div key={rowIdx} className="flex items-stretch gap-1">
            {rowIds.map((id, colIdx) => {
              const keyDef = FLAT_KEY_MAP.get(id);
              if (!keyDef) return null;

              const isPressed =
                pressedCodes.has(keyDef.code) ||
                ((keyDef.code === 'ShiftLeft' || keyDef.code === 'ShiftRight') && shiftActive);
              const isMacroHighlighted = layer === 'macro' && Boolean(keyDef.macroSlot);

              let flexWeight = 1;
              if (id === 'space') flexWeight = 4.2;
              else if (id === 'lshift' || id === 'backspace' || id === 'enter') flexWeight = 1.45;
              else if (id === 'fn') flexWeight = 1.3;

              let surfaceClasses = `${theme.keyBg} ${theme.keyText} ${theme.keyBorder}`;
              if (keyDef.accent || isMacroHighlighted) {
                surfaceClasses = `${theme.accentBg} ${theme.accentText} ${theme.accentBorder}`;
              } else if (
                keyDef.type === 'modifier' ||
                keyDef.type === 'action' ||
                keyDef.type === 'fn'
              ) {
                surfaceClasses = `${theme.modBg} ${theme.modText} ${theme.keyBorder}`;
              }

              const primaryLegend =
                id === 'backspace'
                  ? '⌫'
                  : id === 'lshift'
                    ? '⇧'
                    : id === 'enter'
                      ? '↵'
                      : id === 'fn'
                        ? layer === 'bangla'
                          ? 'EN'
                          : 'বাংলা'
                        : getPrimaryLegend(keyDef);

              const secondaryLegend =
                id === 'space' || id === 'backspace' || id === 'lshift' || id === 'enter' || id === 'fn'
                  ? null
                  : getSecondaryLegend(keyDef);

              const glowShadow = getLightingRingStyle(keyDef, rowIdx, colIdx, isPressed);

              return (
                <button
                  key={id}
                  type="button"
                  onMouseDown={(e) => {
                    e.preventDefault();
                    onVirtualKeyPress(keyDef, rowIdx, colIdx);
                  }}
                  style={{
                    flex: `${flexWeight} 1 0%`,
                    boxShadow: glowShadow
                      ? glowShadow
                      : isPressed
                        ? 'inset 0 2px 4px rgba(0,0,0,0.45)'
                        : '0 2px 0 rgba(0,0,0,0.55)',
                    transform: isPressed ? 'translateY(1.5px)' : 'translateY(0px)',
                  }}
                  className={`keycap-surface relative flex h-11 min-h-[44px] flex-col items-center justify-center rounded-lg border px-1 text-center focus-visible:outline-2 focus-visible:outline-amber-400 cursor-pointer ${surfaceClasses}`}
                  aria-label={`APK Key ${primaryLegend}`}
                >
                  {secondaryLegend && (
                    <span
                      className={`absolute right-1 top-0.5 text-[8px] leading-none font-mono opacity-65 ${
                        keyDef.accent || isMacroHighlighted ? '' : theme.keySubText
                      }`}
                    >
                      {secondaryLegend}
                    </span>
                  )}
                  <span
                    className={`leading-none font-medium truncate max-w-full ${
                      id === 'space'
                        ? 'text-[10px] tracking-wider font-mono opacity-75'
                        : layer === 'bangla'
                          ? 'text-sm'
                          : 'text-sm font-mono'
                    }`}
                  >
                    {id === 'space' ? (layer === 'bangla' ? 'স্পেস' : 'SPACE') : primaryLegend}
                  </span>
                </button>
              );
            })}
          </div>
        ))}
      </div>
    </div>
  );

  if (layoutMorph === 'apk') {
    return renderApkSoftDeck('block');
  }

  const containerWidthClass =
    layoutMorph === 'compact' ? 'max-w-[780px] mr-auto' : 'w-full';

  return (
    <>
      {/* Auto Mobile APK Soft Keyboard on phones (< md) */}
      {renderApkSoftDeck('block md:hidden')}

      {/* Desktop 65% Anodized Mechanical Chassis (>= md) */}
      <div
        className={`hidden md:block ${containerWidthClass} rounded-2xl border ${theme.caseBorder} ${theme.caseBg} p-3.5 sm:p-4 shadow-[0_28px_70px_rgba(0,0,0,0.65)] select-none transition-all duration-150`}
      >
        <div
          className={`rounded-xl border border-black/50 ${theme.plateBg} p-2.5 sm:p-3 overflow-x-auto studio-scroll`}
        >
          <div
            className={`flex flex-col gap-1.5 ${
              layoutMorph === 'compact' ? 'min-w-[660px]' : 'min-w-[780px]'
            }`}
          >
            {KEYBOARD_ROWS.map((row, rowIdx) => (
              <div key={rowIdx} className="flex items-stretch gap-1.5">
                {row.map((keyDef, colIdx) => {
                  const isPressed =
                    pressedCodes.has(keyDef.code) ||
                    (keyDef.code === 'CapsLock' && capsLock) ||
                    ((keyDef.code === 'ShiftLeft' || keyDef.code === 'ShiftRight') && shiftActive);

                  const isMacroHighlighted = layer === 'macro' && Boolean(keyDef.macroSlot);
                  const widthFlex = keyDef.width ?? 1;

                  let surfaceClasses = `${theme.keyBg} ${theme.keyText} ${theme.keyBorder}`;
                  if (keyDef.accent || isMacroHighlighted) {
                    surfaceClasses = `${theme.accentBg} ${theme.accentText} ${theme.accentBorder}`;
                  } else if (
                    keyDef.type === 'modifier' ||
                    keyDef.type === 'action' ||
                    keyDef.type === 'fn'
                  ) {
                    surfaceClasses = `${theme.modBg} ${theme.modText} ${theme.keyBorder}`;
                  }

                  const primaryLegend = getPrimaryLegend(keyDef);
                  const secondaryLegend = getSecondaryLegend(keyDef);
                  const glowShadow = getLightingRingStyle(keyDef, rowIdx, colIdx, isPressed);
                  const addSplitGap =
                    layoutMorph === 'split' && colIdx === SPLIT_LEFT_END_INDEX[rowIdx];

                  return (
                    <button
                      key={keyDef.id}
                      type="button"
                      onMouseDown={(e) => {
                        e.preventDefault();
                        onVirtualKeyPress(keyDef, rowIdx, colIdx);
                      }}
                      style={{
                        flex: `${widthFlex} 1 0%`,
                        marginRight: addSplitGap ? '28px' : undefined,
                        boxShadow: glowShadow
                          ? glowShadow
                          : isPressed
                            ? 'inset 0 2px 4px rgba(0,0,0,0.45)'
                            : 'inset 0 1px 0 rgba(255,255,255,0.08), 0 3px 0 rgba(0,0,0,0.55)',
                        transform: isPressed ? 'translateY(2px)' : 'translateY(0px)',
                      }}
                      className={`keycap-surface relative flex h-12 sm:h-[52px] flex-col justify-between rounded-lg border px-2 py-1.5 text-left focus-visible:outline-2 focus-visible:outline-amber-400 cursor-pointer ${surfaceClasses}`}
                      aria-label={`Key ${primaryLegend}`}
                    >
                      <div className="flex w-full items-start justify-between gap-1">
                        <span
                          className={`leading-none font-medium truncate ${
                            primaryLegend.length > 3
                              ? 'text-[10px] tracking-tight font-mono'
                              : layer === 'bangla'
                                ? 'text-sm sm:text-base'
                                : 'text-xs sm:text-sm font-mono'
                          }`}
                        >
                          {primaryLegend}
                        </span>
                        {secondaryLegend && (
                          <span
                            className={`text-[9px] leading-none font-mono truncate max-w-[38px] ${
                              keyDef.accent || isMacroHighlighted
                                ? 'opacity-80'
                                : theme.keySubText
                            }`}
                          >
                            {secondaryLegend}
                          </span>
                        )}
                      </div>

                      {keyDef.type === 'space' && (
                        <div className="mx-auto mb-0.5 h-0.5 w-16 rounded-full bg-current opacity-25" />
                      )}
                      {keyDef.macroSlot && layer === 'macro' && (
                        <div className="text-[9px] font-mono opacity-75">MACRO</div>
                      )}
                    </button>
                  );
                })}
              </div>
            ))}
          </div>
        </div>
      </div>
    </>
  );
}
