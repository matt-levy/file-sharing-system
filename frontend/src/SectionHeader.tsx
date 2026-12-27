import { Icon } from './Icon';
import type { ComponentProps } from 'react';

type Props = {
  id: string;
  title: string;
  description: string;
  eyebrow?: string;
  icon?: ComponentProps<typeof Icon>['name'];
};

export function SectionHeader({ id, title, description, eyebrow, icon }: Props) {
  return <div className="section-heading"><div>
    {eyebrow && <div className="section-kicker">{eyebrow}</div>}
    <h2 id={id}>{title}</h2><p>{description}</p>
  </div>{icon && <span className="heading-icon"><Icon name={icon} /></span>}</div>;
}
